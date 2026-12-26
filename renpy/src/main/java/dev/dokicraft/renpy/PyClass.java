package dev.dokicraft.renpy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A small Python class object used by init-python class declarations. */
public final class PyClass implements PyObject, PyCallable {
    private final String name;
    private final List<PyClass> bases;
    private final Map<String, Object> attributes = new LinkedHashMap<>();

    public PyClass(String name, List<PyClass> bases) {
        this.name = name;
        this.bases = List.copyOf(bases);
    }

    public String name() { return name; }
    public List<PyClass> bases() { return bases; }
    public Map<String, Object> attributes() { return attributes; }

    public Object findAttribute(String attribute) {
        if (attributes.containsKey(attribute)) return attributes.get(attribute);
        for (PyClass base : bases) {
            Object inherited = base.findAttribute(attribute);
            if (inherited != Missing.INSTANCE) return inherited;
        }
        return Missing.INSTANCE;
    }

    @Override public Object getAttr(String attribute) {
        if (attribute.equals("__name__")) return name;
        Object value = findAttribute(attribute);
        if (value == Missing.INSTANCE) throw new RenPyException("AttributeError: type '" + name + "' has no attribute '" + attribute + "'");
        return value;
    }

    @Override public void setAttr(String attribute, Object value) { attributes.put(attribute, value); }

    @Override public Object call(List<Object> args, Map<String, Object> kwargs) {
        PyInstance instance = new PyInstance(this);
        Object initializer = findAttribute("__init__");
        if (initializer instanceof PyCallable callable) {
            callable.call(prepend(instance, args), kwargs);
        } else if (!args.isEmpty() || !kwargs.isEmpty()) {
            throw new RenPyException("TypeError: " + name + "() takes no arguments");
        }
        return instance;
    }

    static List<Object> prepend(Object first, List<Object> rest) {
        List<Object> result = new ArrayList<>(rest.size() + 1);
        result.add(first);
        result.addAll(rest);
        return result;
    }

    static PyCallable bind(Object instance, Object method) {
        if (!(method instanceof PyCallable callable)) return null;
        return (args, kwargs) -> callable.call(prepend(instance, args), kwargs);
    }

    @Override public String toString() { return "<class '" + name + "'>"; }

    enum Missing { INSTANCE }
}

/** Runtime object created by calling a PyClass. */
final class PyInstance implements PyObject {
    private final PyClass type;
    private final Map<String, Object> attributes = new LinkedHashMap<>();

    PyInstance(PyClass type) { this.type = type; }
    PyClass type() { return type; }

    @Override public Object getAttr(String name) {
        if (name.equals("__class__")) return type;
        if (attributes.containsKey(name)) return attributes.get(name);
        Object value = type.findAttribute(name);
        if (value == PyClass.Missing.INSTANCE)
            throw new RenPyException("AttributeError: '" + type.name() + "' object has no attribute '" + name + "'");
        PyCallable bound = PyClass.bind(this, value);
        return bound == null ? value : bound;
    }

    @Override public void setAttr(String name, Object value) { attributes.put(name, value); }
    @Override public String toString() { return "<" + type.name() + " instance>"; }
}

/** Result of super(CurrentClass, self), resolving methods from the next base class. */
final class PySuper implements PyObject {
    private final PyClass owner;
    private final PyInstance instance;

    PySuper(PyClass owner, PyInstance instance) { this.owner = owner; this.instance = instance; }

    @Override public Object getAttr(String name) {
        for (PyClass base : owner.bases()) {
            Object value = base.findAttribute(name);
            if (value != PyClass.Missing.INSTANCE) {
                PyCallable bound = PyClass.bind(instance, value);
                return bound == null ? value : bound;
            }
        }
        throw new RenPyException("AttributeError: super object has no attribute '" + name + "'");
    }

    @Override public void setAttr(String name, Object value) {
        throw new RenPyException("AttributeError: cannot assign to a super attribute");
    }
}
