/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Gives a test what is logged about failures of the lifecycle listener, until it's closed. */
final class LifecycleLog implements AutoCloseable {

    private final Logger logger = Logger.getLogger(SecretLifecycleListener.class.getName());
    private final Handler handler;

    LifecycleLog(Consumer<LogRecord> log) {
        this.handler = new Handler() {
            @Override
            public void publish(LogRecord entry) {
                log.accept(entry);
            }

            @Override
            public void flush() { }

            @Override
            public void close() { }
        };
        logger.addHandler(handler);
        logger.setUseParentHandlers(false);
    }

    @Override
    public void close() {
        logger.removeHandler(handler);
        logger.setUseParentHandlers(true);
    }
}
