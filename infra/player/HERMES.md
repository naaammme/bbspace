# Hermes 弹幕

`:infra:player` 保留 `HermesSurfaceView` 和 `HermesOverlay`，负责对接 BBSpace 弹幕模型、Compose 和 Media3；`:infra:hermes` 维护 Rust 引擎、JNI 绑定、文字光栅化和 R8 规则。
点播和离线播放提交弹幕窗口与播放状态；直播提交实时消息与播放状态。弹幕需要 Vulkan，视频仍由 Media3 解码。

## 构建

通过 Android SDK Manager 安装 NDK `28.1.13356709`，通过 rustup 安装 Rust，并确保 `cargo` 和 `cargo-ndk` 在 `PATH` 中：

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi
cargo install cargo-ndk --version 4.1.2 --locked
```

Gradle 按 `Cargo.lock` 编译并打包两个 ARM ABI。需要 x86_64 模拟器 APK 时，先运行 `rustup target add x86_64-linux-android`，再运行 `./gradlew :app:assembleDebug -PincludeEmulatorAbi=true`（Windows 使用 `.\gradlew.bat`）。

Rust 和 Kotlin 绑定在 `infra/hermes/native` 下一起维护。更改 JNI 回调签名或按名字查找的字段时，同步检查 `infra/hermes/consumer-rules.pro`，并验证开启混淆的 APK。

着色器源码位于 `infra/hermes/native/crates/hermes-vulkan/src/shaders/`（`glyph.vert` / `glyph.frag`），修改后使用 NDK 自带的 `glslc` 重新生成离线 `.spv`：

```sh
glslc --target-env=vulkan1.0 --target-spv=spv1.0 -O -Werror glyph.vert -o glyph.vert.spv
glslc --target-env=vulkan1.0 --target-spv=spv1.0 -O -Werror glyph.frag -o glyph.frag.spv
```
