# "try" and "try-more" (see ../try.cpp): KoLib's engine on this computer, against llama.cpp built here for its
# processor. cmake -S tools/llama/try -B /tmp/kl-try && cmake --build /tmp/kl-try
cmake_minimum_required(VERSION 3.22)
project(kolib-try LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

set(LLAMA_SRC "${CMAKE_CURRENT_LIST_DIR}/../../../third_party/llama.cpp")
set(KL_SRC "${CMAKE_CURRENT_LIST_DIR}/../../../app/src/main/cpp")

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE ON CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)

add_subdirectory(${LLAMA_SRC} llama)

foreach(name try try-more)
    add_executable(${name} ${CMAKE_CURRENT_LIST_DIR}/../${name}.cpp ${KL_SRC}/kl_llm.cpp)
    target_compile_definitions(${name} PRIVATE KL_LOG_STDERR)
    target_include_directories(${name} PRIVATE
        ${KL_SRC}
        ${LLAMA_SRC}/include
        ${LLAMA_SRC}/common
        ${LLAMA_SRC}/ggml/include
        ${LLAMA_SRC}/tools/mtmd
        ${LLAMA_SRC}/vendor)
    target_link_libraries(${name} llama llama-common mtmd)
endforeach()
