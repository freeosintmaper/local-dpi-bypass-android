cmake_minimum_required(VERSION 3.22.1)

project(localdpi LANGUAGES CXX)

add_library(
    localdpi
    SHARED
    native-socks5.cpp
)

target_compile_features(localdpi PRIVATE cxx_std_20)
target_compile_options(localdpi PRIVATE -Wall -Wextra -Wpedantic)

target_link_libraries(localdpi PRIVATE log)
