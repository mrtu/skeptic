package io.example.polymon.anonymous;

import java.util.Comparator;

public class AnonymousExample {

    public Comparator<String> createComparator() {
        // Anonymous class
        return new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return a.length() - b.length();
            }
        };
    }
}
