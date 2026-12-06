# 用法：cmake -DSHADER_COMP_HEADER=<out.h> -DSHADER_SRC=<in.comp> -P gen_shader_header.cmake
#
# 与 rife-ncnn-vulkan 的 generate_shader_comp_header.cmake 等价，唯一区别：
# 临时文件写在输出头文件旁边，不依赖 CMAKE_CURRENT_BINARY_DIR（-P 脚本模式下可能为空）。
if(NOT DEFINED SHADER_COMP_HEADER OR NOT DEFINED SHADER_SRC)
    message(FATAL_ERROR "SHADER_COMP_HEADER and SHADER_SRC must be defined")
endif()

file(READ ${SHADER_SRC} comp_data)

# 跳过 #version 之前的注释
string(FIND "${comp_data}" "#version" version_start)
if(version_start EQUAL -1)
    message(FATAL_ERROR "no #version found in ${SHADER_SRC}")
endif()
string(SUBSTRING "${comp_data}" ${version_start} -1 comp_data)

# 去掉行首缩进
string(REGEX REPLACE "\n +" "\n" comp_data "${comp_data}")

get_filename_component(SHADER_SRC_NAME_WE ${SHADER_SRC} NAME_WE)
get_filename_component(SHADER_COMP_HEADER_DIR ${SHADER_COMP_HEADER} DIRECTORY)
set(TMP_HEX ${SHADER_COMP_HEADER_DIR}/${SHADER_SRC_NAME_WE}.text2hex.txt)

# text -> hex
file(WRITE ${TMP_HEX} "${comp_data}")
file(READ ${TMP_HEX} comp_data_hex HEX)
string(REGEX REPLACE "([0-9a-f][0-9a-f])" "0x\\1," comp_data_hex "${comp_data_hex}")
string(FIND "${comp_data_hex}" "," tail_comma REVERSE)
string(SUBSTRING "${comp_data_hex}" 0 ${tail_comma} comp_data_hex)

file(WRITE ${SHADER_COMP_HEADER} "static const char ${SHADER_SRC_NAME_WE}_comp_data[] = {${comp_data_hex}};\n")
