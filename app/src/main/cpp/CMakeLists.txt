# 补帧 (RIFE v4.6) + 画质增强 (Real-ESRGAN general-x4v3) 原生模块
# 产出：libenhance.so（Android）/ enhance_core 静态库 + 可选测试程序（主机）
cmake_minimum_required(VERSION 3.22.1)

project(enhance LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# 真机 Vulkan 初始化/单帧自检曾未覆盖；默认关闭，验证设备驱动后再开启。
option(ENHANCE_ENABLE_VULKAN "启用 ncnn Vulkan 初始化与推理" OFF)
option(ENHANCE_LINK_VULKAN "显式链接 libvulkan.so（DT_NEEDED 出现 libvulkan.so）" ON)

set(ENHANCE_ROOT ${CMAKE_CURRENT_SOURCE_DIR})
set(RIFE_DIR ${ENHANCE_ROOT}/third_party/rife-ncnn-vulkan)
set(ENHANCE_GEN_DIR ${CMAKE_CURRENT_BINARY_DIR}/generated)

# ---------------------------------------------------------------- ncnn
# 默认用 vendored 的 arm64-v8a 预编译包；主机侧验证时用 -Dncnn_DIR=<host pkg>/lib/cmake/ncnn 覆盖
if(NOT DEFINED ncnn_DIR)
    if(ANDROID AND DEFINED ANDROID_ABI AND EXISTS ${ENHANCE_ROOT}/third_party/ncnn/${ANDROID_ABI}/lib/cmake/ncnn)
        set(ncnn_DIR ${ENHANCE_ROOT}/third_party/ncnn/${ANDROID_ABI}/lib/cmake/ncnn)
    else()
        set(ncnn_DIR ${ENHANCE_ROOT}/third_party/ncnn/arm64-v8a/lib/cmake/ncnn)
    endif()
endif()
message(STATUS "enhance: ncnn_DIR=${ncnn_DIR}")
find_package(ncnn REQUIRED CONFIG)

# ------------------------------------------------------- SPIR-V 头文件
# rife.cpp / warp.cpp 需要把 .comp 文本转成十六进制字节数组；真正的 SPIR-V 编译在运行时由
# ncnn 的 compile_spirv_module 完成，所以构建期不需要 glslangValidator。
set(ENHANCE_SHADERS
    rife_preproc
    rife_postproc
    rife_preproc_tta
    rife_postproc_tta
    rife_flow_tta_avg
    rife_v2_flow_tta_avg
    rife_v4_flow_tta_avg
    rife_flow_tta_temporal_avg
    rife_v2_flow_tta_temporal_avg
    rife_v4_flow_tta_temporal_avg
    rife_out_tta_temporal_avg
    rife_v4_timestep
    rife_v4_timestep_tta
    warp
    warp_pack4
    warp_pack8)

set(ENHANCE_GENERATED_HEADERS)
foreach(shader ${ENHANCE_SHADERS})
    set(shader_src ${RIFE_DIR}/${shader}.comp)
    set(shader_out ${ENHANCE_GEN_DIR}/${shader}.comp.hex.h)
    add_custom_command(
        OUTPUT ${shader_out}
        COMMAND ${CMAKE_COMMAND} -E make_directory ${ENHANCE_GEN_DIR}
        COMMAND ${CMAKE_COMMAND}
                -DSHADER_COMP_HEADER=${shader_out}
                -DSHADER_SRC=${shader_src}
                -P ${ENHANCE_ROOT}/gen_shader_header.cmake
        DEPENDS ${shader_src} ${ENHANCE_ROOT}/gen_shader_header.cmake
        COMMENT "Generating ${shader}.comp.hex.h"
        VERBATIM)
    list(APPEND ENHANCE_GENERATED_HEADERS ${shader_out})
endforeach()

# ------------------------------------------------------------ 核心库
add_library(enhance_core STATIC
    enhance_core.cpp
    realesrgan.cpp
    ${RIFE_DIR}/rife.cpp
    ${RIFE_DIR}/warp.cpp
    ${ENHANCE_GENERATED_HEADERS})

target_include_directories(enhance_core PUBLIC
    ${ENHANCE_ROOT}
    ${RIFE_DIR}
    ${ENHANCE_GEN_DIR})

target_link_libraries(enhance_core PUBLIC ncnn)
target_compile_definitions(enhance_core PRIVATE
    ENHANCE_ENABLE_VULKAN=$<BOOL:${ENHANCE_ENABLE_VULKAN}>)

# ncnn 的 imported target 通过 INTERFACE_COMPILE_OPTIONS 传了 -fno-rtti -fno-exceptions，
# 且依赖项的接口选项排在目标自身选项之后（实测命令行为 -fexceptions -fno-rtti -fno-exceptions），
# 所以 target_compile_options(-fexceptions) 会被 -fno-exceptions 覆盖。这里直接把 -fno-exceptions
# 从 ncnn 的接口选项里摘掉：enhance_core.cpp 需要 try/catch 拦 std::bad_alloc，
# 否则异常穿过 JNI 会直接 terminate 崩进程。
get_target_property(_ncnn_iface_opts ncnn INTERFACE_COMPILE_OPTIONS)
if(_ncnn_iface_opts)
    list(REMOVE_ITEM _ncnn_iface_opts "-fno-exceptions")
    set_target_properties(ncnn PROPERTIES INTERFACE_COMPILE_OPTIONS "${_ncnn_iface_opts}")
endif()

# ncnn 20261020 预编译的 glslang 引用了 NDK 26 libc++ 未导出的 std::__ndk1::__hash_memory
# （只影响运行时 SPIR-V 编译 / Vulkan 路径），这里补一份弱定义让链接通过。
if(ANDROID)
    target_sources(enhance_core PRIVATE ${ENHANCE_ROOT}/libcxx_hash_memory_shim.cpp)
endif()

# ------------------------------------------------------------ 产物
if(ANDROID)
    add_library(enhance SHARED enhance_jni.cpp)
    target_include_directories(enhance PRIVATE ${ENHANCE_ROOT})
    target_link_libraries(enhance PRIVATE enhance_core android log)
    if(ENHANCE_ENABLE_VULKAN AND ENHANCE_LINK_VULKAN)
        target_link_libraries(enhance PRIVATE vulkan)
    endif()
else()
    # 主机侧功能验证：-DENHANCE_HOST_TEST_SRC=<test.cpp> 时额外产出 enhance_host_test
    if(DEFINED ENHANCE_HOST_TEST_SRC)
        add_executable(enhance_host_test ${ENHANCE_HOST_TEST_SRC})
        target_include_directories(enhance_host_test PRIVATE ${ENHANCE_ROOT})
        target_link_libraries(enhance_host_test PRIVATE enhance_core)
    endif()
    # 主机侧黄金帧对比：-DENHANCE_GOLDEN_TEST_SRC=<test.cpp> 时额外产出 enhance_golden_test
    # （真实跑一次 realesr-general-x4v3 推理，与 testdata/golden 下的黄金图逐像素比对）
    if(DEFINED ENHANCE_GOLDEN_TEST_SRC)
        add_executable(enhance_golden_test ${ENHANCE_GOLDEN_TEST_SRC})
        target_include_directories(enhance_golden_test PRIVATE ${ENHANCE_ROOT})
        target_link_libraries(enhance_golden_test PRIVATE enhance_core)
    endif()
endif()
