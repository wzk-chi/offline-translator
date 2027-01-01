use std::{env, path::PathBuf, process::Command};

fn main() {
    println!("cargo:rerun-if-changed=hy");
    let out = PathBuf::from(env::var_os("OUT_DIR").unwrap()).join("hy");
    let mut cmake = Command::new("cmake");
    cmake.args(["-S", "hy", "-B"]).arg(&out)
        .args(["-G", "Ninja", "-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_shared"]);
    if env::var("CARGO_CFG_TARGET_OS").unwrap() == "android" {
        for key in ["ANDROID_PLATFORM", "ANDROID_ABI", "CMAKE_TOOLCHAIN_FILE"] {
            cmake.arg(format!("-D{key}={}", env::var(key).unwrap()));
        }
    }
    assert!(cmake.status().unwrap().success());
    assert!(Command::new("cmake").arg("--build").arg(&out)
        .args(["--target", "hy", "--parallel", "3"]).status().unwrap().success());
    let dir = out.join("archives");
    println!("cargo:rustc-link-search=native={}", dir.display());
    for name in ["hy", "llama", "ggml", "ggml-cpu", "ggml-base"] {
        println!("cargo:rustc-link-lib=static={name}");
    }
    println!("cargo:rustc-link-lib=dylib=c++_shared");
    println!("cargo:rustc-link-lib=dylib=dl");
}
