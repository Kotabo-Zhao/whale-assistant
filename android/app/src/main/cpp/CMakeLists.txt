cmake_minimum_required(VERSION 3.22.1)
project(dsh_pty LANGUAGES C CXX)

# 检测并启用 ccache 编译启动器加速本地重复构建
find_program(CCACHE_PROGRAM ccache)
if(CCACHE_PROGRAM)
    set(CMAKE_C_COMPILER_LAUNCHER "${CCACHE_PROGRAM}")
    set(CMAKE_CXX_COMPILER_LAUNCHER "${CCACHE_PROGRAM}")
endif()

add_library(dsh_pty SHARED pty_bridge.c)
target_compile_features(dsh_pty PRIVATE c_std_17)
set_target_properties(dsh_pty PROPERTIES
    C_VISIBILITY_PRESET hidden
    CXX_VISIBILITY_PRESET hidden
    VISIBILITY_INLINES_HIDDEN ON
)
# 16KB 页面兼容（Android 15+/荣耀 A16 等）：打包 ELF 必须 16KB 对齐（p_align 0x4000）。
# 外部预编译的 PRoot runner/loader 需按发布检查清单独立核验。
target_link_options(dsh_pty PRIVATE "-Wl,-z,relro,-z,now" "-Wl,--no-undefined" "-Wl,-z,max-page-size=16384")
# Pinned TinyASR native backend; only arm64-v8a is distributed by Whale.
find_program(CARGO_EXECUTABLE cargo HINTS "$ENV{HOME}/.cargo/bin" "$ENV{USERPROFILE}/.cargo/bin" REQUIRED)
if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "TinyASR requires the supported arm64-v8a build")
endif()
set(TINYASR_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/tinyasr")
set(TINYASR_TARGET_DIR "${CMAKE_CURRENT_BINARY_DIR}/tinyasr-cargo")
set(TINYASR_ARCHIVE "${TINYASR_TARGET_DIR}/aarch64-linux-android/release/libtinyasr.a")
file(GLOB_RECURSE TINYASR_SOURCES CONFIGURE_DEPENDS "${TINYASR_DIR}/src/*.rs" "${TINYASR_DIR}/include/*.h")
add_custom_command(OUTPUT "${TINYASR_ARCHIVE}"
    COMMAND "${CMAKE_COMMAND}" -E env "CARGO_TARGET_DIR=${TINYASR_TARGET_DIR}"
        "${CARGO_EXECUTABLE}" build --manifest-path "${TINYASR_DIR}/Cargo.toml"
        --target aarch64-linux-android --release --features c-api --locked --offline
    DEPENDS "${TINYASR_DIR}/Cargo.toml" "${TINYASR_DIR}/Cargo.lock" ${TINYASR_SOURCES}
    WORKING_DIRECTORY "${TINYASR_DIR}"
    VERBATIM)
add_custom_target(tinyasr_rust DEPENDS "${TINYASR_ARCHIVE}")
add_library(tinyasr_static STATIC IMPORTED)
set_target_properties(tinyasr_static PROPERTIES IMPORTED_LOCATION "${TINYASR_ARCHIVE}")
add_dependencies(tinyasr_static tinyasr_rust)
add_library(whale_tinyasr SHARED tinyasr_bridge.c)
add_dependencies(whale_tinyasr tinyasr_rust)
target_include_directories(whale_tinyasr PRIVATE "${TINYASR_DIR}/include")
target_compile_features(whale_tinyasr PRIVATE c_std_17)
target_link_libraries(whale_tinyasr PRIVATE tinyasr_static log dl m)
target_link_options(whale_tinyasr PRIVATE "-Wl,-z,relro,-z,now" "-Wl,--no-undefined" "-Wl,-z,max-page-size=16384" "-Wl,--exclude-libs,ALL")
