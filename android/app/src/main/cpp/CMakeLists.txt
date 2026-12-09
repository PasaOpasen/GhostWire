cmake_minimum_required(VERSION 3.16)
project(ghostwire_jni C)

add_library(ghostwire_jni SHARED ghostwire_jni.c)
target_link_libraries(ghostwire_jni log dl)
