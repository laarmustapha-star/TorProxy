cmake_minimum_required(VERSION 3.22.1)
project(proxyengine_jni)

add_library(proxyengine_jni SHARED proxyengine_jni.cpp)

find_library(log-lib log)

target_include_directories(proxyengine_jni PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}
)

target_link_libraries(proxyengine_jni
        ${log-lib}
)
