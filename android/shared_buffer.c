#define EGL_EGLEXT_PROTOTYPES 1
#define GL_GLEXT_PROTOTYPES 1
#include <jni.h>
#include <android/hardware_buffer_jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl31.h>
#include <GLES2/gl2ext.h>

// The ImageWriter owns the buffer. EGL retains its storage through the external texture.
JNIEXPORT jboolean JNICALL Java_dev_turtle_cam_SharedInput_bind(JNIEnv* env,jclass cls,jobject handle){
    AHardwareBuffer *buffer=AHardwareBuffer_fromHardwareBuffer(env,handle);
    if(!buffer)return JNI_FALSE;
    AHardwareBuffer_Desc desc;
    AHardwareBuffer_describe(buffer,&desc);
    if(desc.format!=AHARDWAREBUFFER_FORMAT_YCbCr_P010 && desc.format!=0x7FA30C0A)return JNI_FALSE;
    EGLDisplay display=eglGetCurrentDisplay();
    PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC client=(void*)eglGetProcAddress("eglGetNativeClientBufferANDROID");
    PFNEGLCREATEIMAGEKHRPROC create=(void*)eglGetProcAddress("eglCreateImageKHR");
    PFNEGLDESTROYIMAGEKHRPROC destroy=(void*)eglGetProcAddress("eglDestroyImageKHR");
    PFNGLEGLIMAGETARGETTEXTURE2DOESPROC attach=(void*)eglGetProcAddress("glEGLImageTargetTexture2DOES");
    if(!client||!create||!destroy||!attach)return JNI_FALSE;
    EGLImageKHR image=create(display,EGL_NO_CONTEXT,EGL_NATIVE_BUFFER_ANDROID,client(buffer),NULL);
    if(image==EGL_NO_IMAGE_KHR)return JNI_FALSE;
    attach(GL_TEXTURE_EXTERNAL_OES,image);
    destroy(display,image);
    return glGetError()==GL_NO_ERROR;
}

