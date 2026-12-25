cmake_minimum_required(VERSION 3.22.1)
project(ventoy_usb_recovery LANGUAGES C)

add_library(ventoy_usb_recovery SHARED
    usb_recovery.c
    ventoy_block_io.c
    ventoy_jni_bridge.c
    ventoy_disk.c
    ventoy_fat_adapter.c
    ventoy_fat_session.c
    ventoy_info.c
    ventoy_partition.c
    ventoy_bootloader.c
    ventoy_format.c
    ventoy_efi.c
    ventoy_install.c
    ventoy_update.c)
set_target_properties(ventoy_usb_recovery PROPERTIES
    C_STANDARD 11
    C_STANDARD_REQUIRED YES
    C_EXTENSIONS NO)
target_compile_options(ventoy_usb_recovery PRIVATE -Wall -Wextra -Werror)

# Reuse the existing GPL FAT library without copying or modifying its sources.
set(VENTOY_FATLIB_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../LinuxGUI/Ventoy2Disk/Lib/fat_io_lib")
add_library(ventoy_fatlib STATIC
    "${VENTOY_FATLIB_DIR}/fat_access.c"
    "${VENTOY_FATLIB_DIR}/fat_cache.c"
    "${VENTOY_FATLIB_DIR}/fat_filelib.c"
    "${VENTOY_FATLIB_DIR}/fat_format.c"
    "${VENTOY_FATLIB_DIR}/fat_misc.c"
    "${VENTOY_FATLIB_DIR}/fat_string.c"
    "${VENTOY_FATLIB_DIR}/fat_table.c"
    "${VENTOY_FATLIB_DIR}/fat_write.c")
set_target_properties(ventoy_fatlib PROPERTIES
    POSITION_INDEPENDENT_CODE ON
    C_STANDARD 11
    C_STANDARD_REQUIRED YES)
target_include_directories(ventoy_fatlib PUBLIC "${VENTOY_FATLIB_DIR}")
target_compile_definitions(ventoy_fatlib PUBLIC
    FATFS_INC_WRITE_SUPPORT=0
    FATFS_INC_FORMAT_SUPPORT=0
    FATFS_DIR_LIST_SUPPORT=0
    FAT_PRINTF=VENTOY_ANDROID_FAT_PRINTF)
# fatlib expects a tuple-style logging macro; provide it via a generated header.
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/ventoy_fat_config.h"
    "#define VENTOY_ANDROID_FAT_PRINTF(args) ((void)0)\n")
target_compile_options(ventoy_fatlib PRIVATE
    -include "${CMAKE_CURRENT_BINARY_DIR}/ventoy_fat_config.h")
target_link_libraries(ventoy_usb_recovery PRIVATE ventoy_fatlib)

# Compile the original exFAT Unicode upcase asset exactly once.
# Keep upstream source and licensing intact; no generated or copied table.
target_sources(ventoy_usb_recovery PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../LinuxGUI/Ventoy2Disk/Lib/exfat/src/mkfs/uctc.c")
