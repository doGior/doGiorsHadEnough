package it.dogior.hadEnough.util

import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

internal object DataClassCopy {
    private class Shape(val copy: Method, val components: List<Method>)

    private val shapes = ConcurrentHashMap<Class<*>, Shape>()
    private val positions = ConcurrentHashMap<Pair<Class<*>, String>, Int>()

    fun with(target: Any, getter: String, value: Any): Any {
        if (Reflect.require(target, getter, allowNull = true) == value) return target
        val type = target.javaClass
        val shape = shapes.getOrPut(type) { shapeOf(type) }
        val current = shape.components.map { it.invoke(target) }.toTypedArray()
        fun changed(index: Int): Any? {
            val arguments = current.copyOf()
            arguments[index] = value
            return shape.copy.invoke(target, *arguments)
                ?.takeIf { Reflect.require(it, getter, allowNull = true) == value }
        }
        positions[type to getter]?.let { index -> changed(index)?.let { return it } }
        shape.copy.parameterTypes.forEachIndexed { index, parameter ->
            if (!boxed(parameter).isInstance(value)) return@forEachIndexed
            changed(index)?.let { copy ->
                positions[type to getter] = index
                return copy
            }
        }
        error("${type.simpleName}: $getter non modificabile")
    }

    private fun shapeOf(type: Class<*>): Shape {
        val methods = type.methods.filter { !Modifier.isStatic(it.modifiers) && !it.isBridge }
        val components = methods.mapNotNull { method ->
            method.name.substringBefore('-').removePrefix("component").toIntOrNull()
                ?.takeIf { method.name.startsWith("component") && method.parameterTypes.isEmpty() }
                ?.let { it to method }
        }.sortedBy { it.first }.map { it.second }
        val copy = methods.first { it.name.substringBefore('-') == "copy" && it.parameterTypes.size == components.size }
        return Shape(copy, components)
    }

    private fun boxed(type: Class<*>): Class<*> = type.kotlin.javaObjectType
}
