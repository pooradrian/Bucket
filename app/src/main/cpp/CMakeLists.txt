cmake_minimum_required(VERSION 3.22.1)
project(bucket_embeddings LANGUAGES CXX)

add_library(
    bucket_embeddings
    SHARED
    native_embeddings.cpp
)

set_target_properties(
    bucket_embeddings
    PROPERTIES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED ON
    CXX_EXTENSIONS OFF
)

target_include_directories(bucket_embeddings PRIVATE llama/include)

find_library(LOG_LIB log)
target_link_libraries(bucket_embeddings ${LOG_LIB} android ${CMAKE_DL_LIBS})
target_link_options(bucket_embeddings PRIVATE -Wl,-z,max-page-size=16384)
target_compile_options(
    bucket_embeddings
    PRIVATE
    -fexceptions
    -frtti
    -fstack-protector-all
    -O2
    -Wall
)
