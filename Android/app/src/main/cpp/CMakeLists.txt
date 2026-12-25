cmake_minimum_required(VERSION 3.22.1)
project(ventoy_usb_recovery LANGUAGES C)

add_library(ventoy_usb_recovery SHARED
    usb_recovery.c
    ventoy_block_io.c
    ventoy_jni_bridge.c
    ventoy_disk.c
    ventoy_fat_adapter.c)
set_target_properties(ventoy_usb_recovery PROPERTIES
    C_STANDARD 11
    C_STANDARD_REQUIRED YES
    C_EXTENSIONS NO)
target_compile_options(ventoy_usb_recovery PRIVATE -Wall -Wextra -Werror)
