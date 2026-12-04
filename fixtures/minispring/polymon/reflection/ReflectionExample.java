package io.example.polymon.reflection;

import java.lang.reflect.Method;

public class ReflectionExample {

    public void invokeReflectively(Object target, String methodName) throws Exception {
        // Reflective call
        Method method = target.getClass().getMethod(methodName);
        method.invoke(target);
    }
}
