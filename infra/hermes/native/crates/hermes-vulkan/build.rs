use naga::back::spv;
use naga::valid::{Capabilities, ValidationFlags, Validator};
use std::fs;
use std::path::{Path, PathBuf};

fn main() {
    let shader_dir = PathBuf::from("src").join("shaders");
    compile_shader(
        &shader_dir.join("glyph.vert.wgsl"),
        naga::ShaderStage::Vertex,
        Path::new(&std::env::var("OUT_DIR").expect("OUT_DIR")).join("glyph.vert.spv"),
    );
    compile_shader(
        &shader_dir.join("glyph.frag.wgsl"),
        naga::ShaderStage::Fragment,
        Path::new(&std::env::var("OUT_DIR").expect("OUT_DIR")).join("glyph.frag.spv"),
    );
}

fn compile_shader(source_path: &Path, stage: naga::ShaderStage, output_path: PathBuf) {
    println!("cargo:rerun-if-changed={}", source_path.display());
    let source = fs::read_to_string(source_path).expect("read WGSL shader");
    let module = naga::front::wgsl::parse_str(&source).expect("parse WGSL shader");
    let info = Validator::new(ValidationFlags::all(), Capabilities::all())
        .validate(&module)
        .expect("validate WGSL shader");
    let mut options = spv::Options::default();
    options
        .flags
        .remove(spv::WriterFlags::ADJUST_COORDINATE_SPACE);
    let pipeline_options = spv::PipelineOptions {
        shader_stage: stage,
        entry_point: "main".to_string(),
    };
    let words =
        spv::write_vec(&module, &info, &options, Some(&pipeline_options)).expect("emit SPIR-V");

    let mut bytes = Vec::with_capacity(words.len() * 4);
    for word in words {
        bytes.extend_from_slice(&word.to_le_bytes());
    }
    fs::write(output_path, bytes).expect("write SPIR-V shader");
}
