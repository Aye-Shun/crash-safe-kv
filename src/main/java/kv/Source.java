package kv;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.PriorityQueue;

/** Entries in key order, one at a time, then null. */
interface Source {
    Entry next() throws IOException;

    static Source of(Iterator<Entry> entries) {
        return () -> entries.hasNext() ? entries.next() : null;
    }

    /**
     * Combines sorted sources into one, using a heap of each source's next entry. When several hold the same key, the
     * one listed first wins, so callers list the newest first.
     */
    static Source merge(List<Source> newestFirst, boolean dropDeleted) throws IOException {
        record Head(Entry entry, int age) {}
        var heads = new PriorityQueue<Head>(Comparator.comparing((Head head) -> head.entry().key()).thenComparing(Head::age));
        var sources = new ArrayList<>(newestFirst);
        for (int age = 0; age < sources.size(); age++) {
            Entry first = sources.get(age).next();
            if (first != null) {
                heads.add(new Head(first, age));
            }
        }
        return new Source() {
            private String last;

            @Override
            public Entry next() throws IOException {
                while (!heads.isEmpty()) {
                    Head head = heads.poll();
                    Entry following = sources.get(head.age()).next();
                    if (following != null) {
                        heads.add(new Head(following, head.age()));
                    }
                    boolean older = head.entry().key().equals(last);
                    last = head.entry().key();
                    if (!older && !(dropDeleted && head.entry().deleted())) {
                        return head.entry();
                    }
                }
                return null;
            }
        };
    }
}
