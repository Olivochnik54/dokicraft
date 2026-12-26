package dev.dokicraft.renpy;

/** Optional Python-style binary operator hook for host-backed values. */
interface PyBinaryOperator {
    Object applyBinary(String operator, Object right);
}
