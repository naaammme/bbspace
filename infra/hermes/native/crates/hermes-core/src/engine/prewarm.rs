use super::{effective_end_ms, ScheduledDanmaku};
use crate::config::{EngineConfig, TextWorkerConfig};
use crate::filter::DanmakuFilters;
use hermes_text::{RasterizedText, TextCacheKey, TextEngine, TextRasterizer, TextStyle};
use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{mpsc, Arc, Condvar, Mutex};
use std::thread::{self, JoinHandle};

const MAX_PREWARM_DRAIN_PER_TICK: usize = 256;
const MAX_PREWARM_IN_FLIGHT: usize = 64;
const MAX_PREWARM_CACHE_BYTES: usize = 12 * 1024 * 1024;
const PREWARM_HIGH_WATERMARK_BYTES: usize = 8 * 1024 * 1024;
const PREWARM_EXPIRE_GRACE_MS: u64 = 2_000;

struct PrewarmJob {
    generation: u64,
    start_time_ms: u64,
    text: Arc<str>,
    style: TextStyle,
    key: TextCacheKey,
}

struct PrewarmResult {
    generation: u64,
    start_time_ms: u64,
    key: TextCacheKey,
    rasterized: Option<RasterizedText>,
}

struct QueueState {
    generation: u64,
    shutdown: bool,
    jobs: VecDeque<PrewarmJob>,
}

/// 异步文本 pre-warm 工作池与本地缓存：在后台完成系统字体光栅化，
/// 不与渲染线程的 AlphaAtlas 发生锁竞争。
pub(crate) struct TextPrewarmer {
    pool: PrewarmWorkerPool,
    cache_capacity: usize,
    cache_bytes: usize,
    submitted: HashSet<TextCacheKey>,
    cache: HashMap<TextCacheKey, RasterizedText>,
    order: VecDeque<(u64, TextCacheKey)>,
    #[cfg(test)]
    hits: u64,
    jobs_scratch: Vec<PrewarmJob>,
}

impl TextPrewarmer {
    pub(crate) fn new(rasterizer: Arc<dyn TextRasterizer>, config: &TextWorkerConfig) -> Self {
        Self {
            pool: PrewarmWorkerPool::new(rasterizer, config),
            cache_capacity: config.cache_capacity,
            cache_bytes: 0,
            submitted: HashSet::new(),
            cache: HashMap::new(),
            order: VecDeque::new(),
            #[cfg(test)]
            hits: 0,
            jobs_scratch: Vec::new(),
        }
    }

    #[cfg(test)]
    pub(crate) fn cached_len(&self) -> usize {
        self.cache.len()
    }

    #[cfg(test)]
    pub(crate) fn hits(&self) -> u64 {
        self.hits
    }

    pub(crate) fn reset_generation(&mut self) {
        self.pool.reset_generation();
        self.submitted.clear();
    }

    pub(crate) fn clear(&mut self) {
        self.reset_generation();
        self.cache.clear();
        self.cache_bytes = 0;
        self.order.clear();
        test_stat!(self.hits = 0);
    }

    pub(crate) fn take_cached(&mut self, key: &TextCacheKey) -> Option<RasterizedText> {
        let warmed = self.cache.remove(key)?;
        self.cache_bytes = self.cache_bytes.saturating_sub(warmed.pixels.len());
        self.trim_dead_order_head();
        test_stat!(self.hits = self.hits.saturating_add(1));
        Some(warmed)
    }

    fn trim_dead_order_head(&mut self) {
        while self
            .order
            .front()
            .is_some_and(|(_, head)| !self.cache.contains_key(head))
        {
            self.order.pop_front();
        }
    }

    pub(crate) fn prune_for_window(&mut self, now_ms: u64, lookahead_end_ms: u64) {
        let min_ms = now_ms.saturating_sub(PREWARM_EXPIRE_GRACE_MS);
        let cache = &mut self.cache;
        let cache_bytes = &mut self.cache_bytes;
        self.order.retain(|(start_ms, key)| {
            if *start_ms >= min_ms && *start_ms <= lookahead_end_ms {
                cache.contains_key(key)
            } else {
                if let Some(evicted) = cache.remove(key) {
                    *cache_bytes = cache_bytes.saturating_sub(evicted.pixels.len());
                }
                false
            }
        });
    }

    fn prune_past(&mut self, now_ms: u64) {
        while let Some((start_ms, _)) = self.order.front() {
            if start_ms.saturating_add(PREWARM_EXPIRE_GRACE_MS) >= now_ms {
                break;
            }
            if let Some((_, key)) = self.order.pop_front() {
                if let Some(evicted) = self.cache.remove(&key) {
                    self.cache_bytes = self.cache_bytes.saturating_sub(evicted.pixels.len());
                }
            }
        }
        self.trim_dead_order_head();
    }

    pub(crate) fn drain_results(&mut self) -> usize {
        if !self.pool.is_enabled() {
            return 0;
        }
        let mut drained = 0usize;
        let active_generation = self.pool.current_generation();
        while drained < MAX_PREWARM_DRAIN_PER_TICK {
            let Ok(result) = self.pool.results_rx.try_recv() else {
                break;
            };
            drained += 1;
            if result.generation != active_generation {
                continue;
            }
            self.submitted.remove(&result.key);
            let Some(rasterized) = result.rasterized else {
                continue;
            };
            let bytes = rasterized.pixels.len();
            if self.cache_capacity == 0 || bytes > MAX_PREWARM_CACHE_BYTES {
                continue;
            }
            if self.cache.contains_key(&result.key) {
                continue;
            }
            self.trim_dead_order_head();
            // 缓存触顶时不淘汰队首（更临近播出的弹幕），宁可跳过较远的预热结果。
            if self.cache.len() >= self.cache_capacity
                || self.cache_bytes + bytes > MAX_PREWARM_CACHE_BYTES
            {
                continue;
            }
            self.order
                .push_back((result.start_time_ms, result.key.clone()));
            self.cache_bytes += bytes;
            self.cache.insert(result.key, rasterized);
        }
        drained
    }

    pub(crate) fn enqueue_window(
        &mut self,
        pending: &[ScheduledDanmaku],
        next_prewarm: &mut usize,
        now_ms: u64,
        config: &EngineConfig,
        text_engine: &TextEngine,
        filters: &DanmakuFilters,
    ) {
        if !self.pool.is_enabled() || self.cache_capacity == 0 {
            return;
        }
        self.prune_past(now_ms);
        let lookahead_end_ms = now_ms.saturating_add(config.text_worker.prewarm_lookahead_ms);
        let generation = self.pool.current_generation();
        self.jobs_scratch.clear();
        while *next_prewarm < pending.len()
            && pending[*next_prewarm].item.timeline.start_time_ms <= lookahead_end_ms
            && self.submitted.len() < MAX_PREWARM_IN_FLIGHT
            && self.cache_bytes < PREWARM_HIGH_WATERMARK_BYTES
            && self.cache.len() < self.cache_capacity
        {
            let item = &pending[*next_prewarm].item;
            *next_prewarm += 1;
            if effective_end_ms(config, item) <= now_ms || !filters.allows(item) {
                continue;
            }
            let resolved = item.resolve_text(config);
            let key = resolved.as_ref().map_or(&item.cache_key, |(_, key)| key);
            if !text_engine.contains_key(key)
                && !self.cache.contains_key(key)
                && self.submitted.insert(key.clone())
            {
                let (style, key) =
                    resolved.unwrap_or_else(|| (item.style.clone(), item.cache_key.clone()));
                self.jobs_scratch.push(PrewarmJob {
                    generation,
                    start_time_ms: item.timeline.start_time_ms,
                    text: Arc::clone(&item.text),
                    style,
                    key,
                });
            }
        }
        if !self.jobs_scratch.is_empty() {
            self.pool.enqueue(self.jobs_scratch.drain(..));
        }
    }
}

struct PrewarmWorkerPool {
    generation: Arc<AtomicU64>,
    shared: Arc<(Mutex<QueueState>, Condvar)>,
    results_rx: mpsc::Receiver<PrewarmResult>,
    workers: Vec<JoinHandle<()>>,
}

impl PrewarmWorkerPool {
    fn new(rasterizer: Arc<dyn TextRasterizer>, config: &TextWorkerConfig) -> Self {
        let (results_tx, results_rx) = mpsc::channel();
        let generation = Arc::new(AtomicU64::new(1));
        let shared = Arc::new((
            Mutex::new(QueueState {
                generation: 1,
                shutdown: false,
                jobs: VecDeque::new(),
            }),
            Condvar::new(),
        ));

        let mut workers = Vec::new();
        if config.worker_threads > 0 && config.prewarm_lookahead_ms > 0 {
            for index in 0..config.worker_threads {
                let worker_rasterizer = Arc::clone(&rasterizer);
                let worker_gen = Arc::clone(&generation);
                let worker_shared = Arc::clone(&shared);
                let worker_tx = results_tx.clone();
                if let Ok(handle) = thread::Builder::new()
                    .name(format!("HermesTextWarm-{index}"))
                    .spawn(move || {
                        worker_loop(worker_rasterizer, worker_gen, worker_shared, worker_tx);
                    })
                {
                    workers.push(handle);
                }
            }
        }

        Self {
            generation,
            shared,
            results_rx,
            workers,
        }
    }

    fn is_enabled(&self) -> bool {
        !self.workers.is_empty()
    }

    fn current_generation(&self) -> u64 {
        self.generation.load(Ordering::Acquire)
    }

    fn enqueue(&self, jobs: impl IntoIterator<Item = PrewarmJob>) {
        if self.workers.is_empty() {
            return;
        }
        let (lock, condvar) = &*self.shared;
        let mut state = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let mut added = false;
        for job in jobs {
            if job.generation == state.generation {
                state.jobs.push_back(job);
                added = true;
            }
        }
        if added {
            condvar.notify_all();
        }
    }

    fn reset_generation(&self) -> u64 {
        let (lock, _) = &*self.shared;
        let mut state = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.jobs.clear();
        state.generation = state.generation.saturating_add(1);
        self.generation.store(state.generation, Ordering::Release);
        state.generation
    }
}

impl Drop for PrewarmWorkerPool {
    fn drop(&mut self) {
        {
            let (lock, condvar) = &*self.shared;
            let mut state = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            state.shutdown = true;
            state.jobs.clear();
            condvar.notify_all();
        }
        for handle in self.workers.drain(..) {
            let _ = handle.join();
        }
    }
}

fn worker_loop(
    rasterizer: Arc<dyn TextRasterizer>,
    generation_counter: Arc<AtomicU64>,
    shared: Arc<(Mutex<QueueState>, Condvar)>,
    results_tx: mpsc::Sender<PrewarmResult>,
) {
    loop {
        let job = {
            let (lock, condvar) = &*shared;
            let mut state = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            loop {
                if state.shutdown {
                    return;
                }
                if let Some(job) = state.jobs.pop_front() {
                    if job.generation == state.generation {
                        break job;
                    }
                    continue;
                }
                state = condvar
                    .wait(state)
                    .unwrap_or_else(|poisoned| poisoned.into_inner());
            }
        };

        if generation_counter.load(Ordering::Acquire) != job.generation {
            continue;
        }
        let rasterized = rasterizer
            .rasterize(&job.text, &job.style, job.key.clone())
            .filter(|raster| raster.key == job.key && raster.is_valid());
        if generation_counter.load(Ordering::Acquire) != job.generation {
            continue;
        }
        if results_tx
            .send(PrewarmResult {
                generation: job.generation,
                start_time_ms: job.start_time_ms,
                key: job.key,
                rasterized,
            })
            .is_err()
        {
            return;
        }
    }
}
