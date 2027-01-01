#include <jni.h>
#include <stddef.h>

extern void wp_road_bend_radii(const double *coordinates, double *radii, size_t count);

JNIEXPORT jint JNICALL Java_org_pepsoft_worldpainter_RoadBendMath_nativeVersion
  (JNIEnv *env, jclass type) {
    (void) env;
    (void) type;
    return 1;
}

JNIEXPORT jdoubleArray JNICALL Java_org_pepsoft_worldpainter_RoadBendMath_nativeRadii
  (JNIEnv *env, jclass type, jdoubleArray curves) {
    (void) type;
    jsize count = (*env)->GetArrayLength(env, curves) / 8;
    jdoubleArray result = (*env)->NewDoubleArray(env, count);
    if (result == NULL || count == 0) {
        return result;
    }

    jdouble *coordinates = (*env)->GetDoubleArrayElements(env, curves, NULL);
    if (coordinates == NULL) {
        return NULL;
    }
    jdouble *radii = (*env)->GetDoubleArrayElements(env, result, NULL);
    if (radii == NULL) {
        (*env)->ReleaseDoubleArrayElements(env, curves, coordinates, JNI_ABORT);
        return NULL;
    }
    wp_road_bend_radii(coordinates, radii, (size_t) count);
    (*env)->ReleaseDoubleArrayElements(env, result, radii, 0);
    (*env)->ReleaseDoubleArrayElements(env, curves, coordinates, JNI_ABORT);
    return result;
}
