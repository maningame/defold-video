#pragma once

#include <jni.h>
#include <string>

struct ANativeActivity
{
    jobject clazz;
};

namespace dmAndroid
{
extern JavaVM* g_Vm;
extern ANativeActivity g_Activity;

struct ThreadAttacher
{
    JNIEnv* GetEnv()
    {
        JNIEnv* env = 0;
        g_Vm->GetEnv((void**)&env, JNI_VERSION_1_6);
        return env;
    }

    ANativeActivity* GetActivity() { return &g_Activity; }
};

inline jclass LoadClass(JNIEnv* env, const char* name)
{
    std::string path = name;

    for (size_t i = 0; i < path.size(); ++i)
        path[i] = path[i] == '.' ? '/' : path[i];

    return env->FindClass(path.c_str());
}
} // namespace dmAndroid
