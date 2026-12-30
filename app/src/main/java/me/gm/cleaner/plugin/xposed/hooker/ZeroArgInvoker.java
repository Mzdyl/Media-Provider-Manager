package me.gm.cleaner.plugin.xposed.hooker;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Invokes a zero-argument {@link Method} using a shared empty argument array so Kotlin's vararg
 * call site does not allocate a fresh {@code Object[0]} on every hooked MediaProvider IPC call.
 */
final class ZeroArgInvoker {
    private static final Object[] EMPTY_ARGS = new Object[0];

    static Object invoke(Method method, Object receiver)
            throws IllegalAccessException, InvocationTargetException {
        return method.invoke(receiver, EMPTY_ARGS);
    }

    private ZeroArgInvoker() {}
}
