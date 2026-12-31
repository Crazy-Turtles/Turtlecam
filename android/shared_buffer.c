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


#include <stdlib.h>
#include <stdint.h>

// One pending EGLImage and one displayed texture. Each upload creates a new
// sibling so the producer never writes storage still sampled by the renderer.
typedef struct {
    EGLDisplay display;
    EGLImageKHR image;
    EGLSyncKHR fence;
    PFNEGLDESTROYIMAGEKHRPROC destroy;
    PFNEGLDESTROYSYNCKHRPROC drop;
    PFNEGLCLIENTWAITSYNCKHRPROC poll;
    PFNGLEGLIMAGETARGETTEXTURE2DOESPROC attach;
} PreviewImage;

JNIEXPORT void JNICALL Java_dev_turtle_cam_GpuPreview_discard(JNIEnv *env,jclass cls,jlong id){
    PreviewImage *p=(PreviewImage*)(intptr_t)id;
    if(!p)return;
    if(p->fence)p->drop(p->display,p->fence);
    if(p->image)p->destroy(p->display,p->image);
    free(p);
}

JNIEXPORT jlong JNICALL Java_dev_turtle_cam_GpuPreview_exportFrame(JNIEnv *env,jclass cls,jint buffer,jint width,jint height,jboolean fp16){
    PreviewImage *p=calloc(1,sizeof(*p));
    if(!p)return -1;
    p->display=eglGetCurrentDisplay();
    PFNEGLCREATEIMAGEKHRPROC create=(void*)eglGetProcAddress("eglCreateImageKHR");
    PFNEGLCREATESYNCKHRPROC sync=(void*)eglGetProcAddress("eglCreateSyncKHR");
    p->destroy=(void*)eglGetProcAddress("eglDestroyImageKHR");
    p->drop=(void*)eglGetProcAddress("eglDestroySyncKHR");
    p->poll=(void*)eglGetProcAddress("eglClientWaitSyncKHR");
    p->attach=(void*)eglGetProcAddress("glEGLImageTargetTexture2DOES");
    if(!create||!sync||!p->destroy||!p->drop||!p->poll||!p->attach){free(p);return -2;}
    GLint previous,unpack,row;
    glGetIntegerv(GL_TEXTURE_BINDING_2D,&previous);
    glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING,&unpack);
    glGetIntegerv(GL_UNPACK_ROW_LENGTH,&row);
    GLuint texture;
    glGenTextures(1,&texture);
    glBindTexture(GL_TEXTURE_2D,texture);
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
    glBindBuffer(GL_PIXEL_UNPACK_BUFFER,buffer);
    glPixelStorei(GL_UNPACK_ROW_LENGTH,0);
    glMemoryBarrier(GL_PIXEL_BUFFER_BARRIER_BIT);
    glTexImage2D(GL_TEXTURE_2D,0,fp16?GL_RGBA16F:GL_RGBA8,width,height,0,GL_RGBA,fp16?GL_HALF_FLOAT:GL_UNSIGNED_BYTE,0);
    glPixelStorei(GL_UNPACK_ROW_LENGTH,row);
    glBindBuffer(GL_PIXEL_UNPACK_BUFFER,unpack);
    glBindTexture(GL_TEXTURE_2D,previous);
    int error=glGetError();
    EGLint attrs[]={EGL_IMAGE_PRESERVED_KHR,EGL_TRUE,EGL_NONE};
    if(!error)p->image=create(p->display,eglGetCurrentContext(),EGL_GL_TEXTURE_2D_KHR,(EGLClientBuffer)(uintptr_t)texture,attrs);
    glDeleteTextures(1,&texture);
    if(p->image)p->fence=sync(p->display,EGL_SYNC_FENCE_KHR,NULL);
    if(!p->fence){
        int reason=error?error:eglGetError();
        Java_dev_turtle_cam_GpuPreview_discard(env,cls,(jlong)(intptr_t)p);
        return -reason;
    }
    glFlush();
    return (jlong)(intptr_t)p;
}

JNIEXPORT jint JNICALL Java_dev_turtle_cam_GpuPreview_importFrame(JNIEnv *env,jclass cls,jlong id){
    PreviewImage *p=(PreviewImage*)(intptr_t)id;
    if(!p || eglGetCurrentDisplay()!=p->display)return -1;
    EGLint state=p->poll(p->display,p->fence,0,0);
    if(state==EGL_TIMEOUT_EXPIRED_KHR)return 0;
    if(state!=EGL_CONDITION_SATISFIED_KHR)return -eglGetError();
    p->attach(GL_TEXTURE_2D,p->image);
    int error=glGetError();
    return error?-error:1;
}

#include <android/native_window_jni.h>
#include <android/data_space.h>
JNIEXPORT jboolean JNICALL Java_dev_turtle_cam_GpuPreview_signalDisplay(JNIEnv *env,jclass type,jobject surface,jint transfer){
    ANativeWindow *window=ANativeWindow_fromSurface(env,surface);
    if(!window)return JNI_FALSE;
    int space=transfer==1?ADATASPACE_BT2020_HLG:transfer==2?ADATASPACE_BT2020_PQ:ADATASPACE_SRGB;
    int result=ANativeWindow_setBuffersDataSpace(window,space);
    ANativeWindow_release(window);
    return result==0;
}
