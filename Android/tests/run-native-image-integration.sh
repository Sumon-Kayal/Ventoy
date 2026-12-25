#!/usr/bin/env bash
# Host-only. Compiles the same native production engine as Android.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -B tests/test_native_image_integration.py
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
src=app/src/main/cpp
fatlib=../LinuxGUI/Ventoy2Disk/Lib/fat_io_lib
printf '%s\n' '#define FAT_PRINTF(args) ((void)0)' > "$work/fat_config.h"
flags=(-std=c11 -g -O1 -pthread -fsanitize=address,undefined -fno-sanitize-recover=all
  -DFATFS_INC_WRITE_SUPPORT=0 -DFATFS_INC_FORMAT_SUPPORT=0 -DFATFS_DIR_LIST_SUPPORT=0
  -I"$src" -I"$fatlib" -include "$work/fat_config.h")
objects=()
for source in fat_access fat_cache fat_filelib fat_format fat_misc fat_string fat_table fat_write; do
  "${CC:-cc}" "${flags[@]}" -c "$fatlib/$source.c" -o "$work/$source.o"
  objects+=("$work/$source.o")
done
"${CC:-cc}" "${flags[@]}" -Wall -Wextra -Werror \
  "$src"/ventoy_{block_io,disk,partition,bootloader,format,fat_adapter,fat_session,info,efi,install,update}.c \
  ../LinuxGUI/Ventoy2Disk/Lib/exfat/src/mkfs/uctc.c tests/native_image_driver.c \
  "${objects[@]}" -o "$work/native_image_driver"
python3 tests/native_image_integration.py --driver "$work/native_image_driver" "$@"
