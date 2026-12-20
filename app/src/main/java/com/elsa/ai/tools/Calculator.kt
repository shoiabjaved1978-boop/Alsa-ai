package com.elsa.ai.tools

import kotlin.math.*

/** Recursive descent evaluator: + - * / % ^, parentheses and common functions. */
object Calculator {
    fun eval(input: String): Double {
        val s = input.replace(" ", "").replace('×', '*').replace('÷', '/')
        require(s.length in 1..300) { "Bad expression" }
        var pos = 0
        fun eat(c: Char): Boolean = if (pos < s.length && s[pos] == c) { pos++; true } else false

        fun expr(): Double {
            fun unary(): Double {
                if (eat('-')) return -unary()
                if (eat('+')) return unary()
                var v: Double
                if (eat('(')) {
                    v = expr(); require(eat(')')) { "Missing )" }
                } else if (pos < s.length && s[pos].isLetter()) {
                    val start = pos
                    while (pos < s.length && s[pos].isLetter()) pos++
                    v = when (val name = s.substring(start, pos).lowercase()) {
                        "pi" -> PI
                        "e" -> E
                        else -> {
                            require(eat('(')) { "Missing (" }
                            val a = expr(); require(eat(')')) { "Missing )" }
                            when (name) {
                                "sqrt" -> sqrt(a); "sin" -> sin(a); "cos" -> cos(a); "tan" -> tan(a)
                                "log" -> log10(a); "ln" -> ln(a); "abs" -> abs(a)
                                else -> throw IllegalArgumentException("Unknown function $name")
                            }
                        }
                    }
                } else {
                    val start = pos
                    while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                    v = s.substring(start, pos).toDoubleOrNull() ?: throw IllegalArgumentException("Number expected")
                }
                if (eat('^')) v = v.pow(unary())
                return v
            }
            fun term(): Double {
                var v = unary()
                while (true) v = when {
                    eat('*') -> v * unary()
                    eat('/') -> v / unary()
                    eat('%') -> v % unary()
                    else -> return v
                }
            }
            var v = term()
            while (true) v = when {
                eat('+') -> v + term()
                eat('-') -> v - term()
                else -> return v
            }
        }
        val result = expr()
        require(pos == s.length) { "Unexpected '${s[pos]}'" }
        require(result.isFinite()) { "Result is not a finite number" }
        return result
    }
}
