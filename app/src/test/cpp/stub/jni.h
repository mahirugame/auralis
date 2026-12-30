#include <stdint.h>
typedef int jint; typedef long long jlong; typedef float jfloat; typedef unsigned char jboolean; typedef void *jobject;
struct N; typedef const struct N *JNIEnv;
struct N { void *(*GetDirectBufferAddress)(JNIEnv *, jobject); jlong (*GetDirectBufferCapacity)(JNIEnv *, jobject); };
#define JNIEXPORT
#define JNICALL
