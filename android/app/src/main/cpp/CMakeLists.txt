# Builds libnardi: the shared C++ engine subset (the same pybind-free, SFML-free,
# torch-free sources iOS and DecisionEngine/tests/native compile) plus the 1:1
# JNI mirror of nardi_c_api.h.
#
# Two consumers:
#   * AGP/NDK (externalNativeBuild): one libnardi.so per ABI inside the APK.
#   * Host build (Gradle task :app:buildHostEngine): libnardi for the build
#     machine's JVM, so the JNI smoke test runs as a plain JVM unit test.
cmake_minimum_required(VERSION 3.22.1)
project(nardi CXX)

if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

get_filename_component(NARDI_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
set(DE "${NARDI_ROOT}/DecisionEngine")
set(CE "${NARDI_ROOT}/CoreEngine")

add_library(nardi SHARED
    nardi_jni.cpp
    ${DE}/nardi_c_api.cpp
    ${DE}/analyzer_line.cpp
    ${DE}/counterfactual.cpp
    ${DE}/game_record.cpp
    ${DE}/game_review.cpp
    ${DE}/nardi_engine.cpp
    ${DE}/nardi_infer.cpp
    ${DE}/nardi_core.cpp
    ${DE}/lookahead_batch.cpp
    ${DE}/mcts_node.cpp
    ${DE}/scenario_config.cpp
    ${DE}/target_model.cpp
    ${CE}/Auxilaries.cpp
    ${CE}/Board.cpp
    ${CE}/Controller.cpp
    ${CE}/Game.cpp
    ${CE}/Monitors.cpp
    ${CE}/ReaderWriter.cpp
    ${CE}/TerminalRW.cpp
    ${CE}/ScenarioBuilder.cpp
)
target_include_directories(nardi PRIVATE ${DE} ${CE})
# The engine version (nardi_engine_version), from the one shared version file.
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${NARDI_ROOT}/shared/version.xcconfig")
file(STRINGS "${NARDI_ROOT}/shared/version.xcconfig" NARDI_VERSION_LINE REGEX "^NARDI_ENGINE_VERSION")
string(REGEX REPLACE "^NARDI_ENGINE_VERSION[ \t]*=[ \t]*([^ \t]+).*$" "\\1" NARDI_ENGINE_VERSION "${NARDI_VERSION_LINE}")
target_compile_definitions(nardi PRIVATE NARDI_ENGINE_VERSION=${NARDI_ENGINE_VERSION})
# C++23, as the native test and iOS build use. Spelled as a flag because CMake
# 3.22 (the AGP default) has no CXX23 dialect for AppleClang. The -Wno flags
# keep the log readable; the engine sources are not ours to clean up here.
target_compile_options(nardi PRIVATE -std=c++2b -O2 -Wno-reorder-ctor -Wno-unused-private-field)

if(ANDROID)
    target_link_libraries(nardi PRIVATE log)
else()
    find_package(JNI REQUIRED)
    target_include_directories(nardi PRIVATE ${JNI_INCLUDE_DIRS})
endif()
