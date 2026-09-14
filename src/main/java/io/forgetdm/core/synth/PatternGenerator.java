package io.forgetdm.core.synth;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.BiFunction;

/** Bounded template generation, deliberately not an arbitrary regular-expression interpreter. */
final class PatternGenerator {
    private PatternGenerator() {}
    private record Symbol(int literal, String alphabet) {}

    static BiFunction<Long, Random, String> compile(String pattern) {
        if (pattern == null || pattern.isBlank()) throw new IllegalArgumentException("PATTERN requires a template");
        List<Symbol> symbols = new ArrayList<>();
        int[] codePoints = pattern.codePoints().toArray();
        for (int i = 0; i < codePoints.length; i++) {
            int point = codePoints[i];
            boolean escaped = point == '\\';
            if (escaped) {
                if (++i >= codePoints.length) throw new IllegalArgumentException("PATTERN has an unfinished escape");
                point = codePoints[i];
            }
            if (Character.isISOControl(point)) throw new IllegalArgumentException("PATTERN must not contain control characters");
            String alphabet = escaped ? null : switch (point) {
                case '#' -> "0123456789";
                case 'A' -> "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
                case 'a' -> "abcdefghijklmnopqrstuvwxyz";
                case '*' -> "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
                default -> null;
            };
            symbols.add(new Symbol(point, alphabet));
            if (symbols.size() > 1024) throw new IllegalArgumentException("PATTERN output is limited to 1024 characters");
        }
        List<Symbol> compiled = List.copyOf(symbols);
        return (row, random) -> {
            StringBuilder output = new StringBuilder();
            for (Symbol symbol : compiled) {
                if (symbol.alphabet() == null) output.appendCodePoint(symbol.literal());
                else output.append(symbol.alphabet().charAt(random.nextInt(symbol.alphabet().length())));
            }
            return output.toString();
        };
    }
}
