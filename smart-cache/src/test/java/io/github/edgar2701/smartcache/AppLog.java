// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** What the examples log with `System.getLogger("app")`, which without another backend goes to `java.util.logging`. */
public final class AppLog {
    public static List<LogRecord> during(Runnable block) {
        List<LogRecord> records = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger logger = Logger.getLogger("app");
        logger.addHandler(handler);
        try {
            block.run();
        } finally {
            logger.removeHandler(handler);
        }
        return records;
    }
}
