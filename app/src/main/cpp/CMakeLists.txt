cmake_minimum_required(VERSION 3.22.1)

project("uiphysics" LANGUAGES CXX)

add_library(uiphysics SHARED
    ui_physics_engine.cpp
    milo_native_core.cpp
)

set_target_properties(uiphysics PROPERTIES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED ON
    CXX_EXTENSIONS OFF
)

target_compile_options(uiphysics PRIVATE -O3 -fvisibility=hidden)

find_library(log-lib log)
find_library(jnigraphics-lib jnigraphics)

target_link_libraries(uiphysics
    ${log-lib}
    ${jnigraphics-lib}
)
