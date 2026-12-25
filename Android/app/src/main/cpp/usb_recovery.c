#include <jni.h>
#include <errno.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>

/* The Java UsbDeviceConnection owns fd. Never close or reclaim it here. */
JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeUsbRecovery_clearHaltNative(
        JNIEnv *env, jclass clazz, jint fd, jint endpoint_address) {
    (void)env;
    (void)clazz;
    if (fd < 0 || (endpoint_address & ~0x8f) != 0 ||
            (endpoint_address & 0x0f) == 0) {
        return -EINVAL;
    }

    /* usbfs clears the device halt and resets the host endpoint toggle. */
    unsigned int endpoint = (unsigned int)endpoint_address;
    if (ioctl(fd, USBDEVFS_CLEAR_HALT, &endpoint) == -1) {
        return -errno;
    }
    return 0;
}
