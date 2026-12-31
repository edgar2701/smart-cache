# Logs

Which logs the library and the Valkey client write, and how to send them where you need.

Back to the [README](../README.md).

- The library logs through `System.Logger` (name `io.github.edgar2701.smartcache`). Its logs and exceptions never hold keys, values or passwords. Some lines are written on GLIDE's threads: the handler behind your `System.Logger` **must not block**, or it delays the requests to Valkey.
- To send the library's log to SLF4J, add `org.slf4j:slf4j-jdk-platform-logging`, of the same version as your `slf4j-api`, to **your** application: it is not a dependency of this library. It routes every `System.Logger` of the JVM, not only this one.
- The Valkey client (GLIDE) has its own **native log, which goes to standard output and can show addresses**. It is not the log of this library. `SmartCaches.setValkeyClientLog(level)` sets its level for the whole JVM: `OFF`, `ERROR`, `WARNING` or `INFO`. There is no more detail because it is not verified that the password stays out of it. It can be called at any moment; call it before the first `remote` or `tiered` to cover their lines too.
- If the output of your application is JSON, those lines break it: they are plain text with colors. `OFF` silences them, and `SmartCaches.setValkeyClientLog(level, fileName)` sends them to files `glide-logs/<fileName>.<date and hour>` under the working directory (the environment variable `GLIDE_LOG_DIR` sets another directory; an absolute `fileName` is used as it is, whatever `GLIDE_LOG_DIR` says). **The directory where the files end up must stay writable:** the call checks it once, but if a file cannot be created later, the client can end the whole process. Use a directory where only your application can write.

<!-- example: ValkeyClientLog.kt -->
```kotlin
import io.github.edgar2701.smartcache.SmartCaches

/** Call it before you create the first SmartCaches. */
fun configureValkeyClientLog() {
    SmartCaches.setValkeyClientLog(System.Logger.Level.WARNING)
}

/** Call it before you create the first SmartCaches: the Valkey client logs to files, not to standard output. */
fun configureValkeyClientLogForJsonOutput() {
    SmartCaches.setValkeyClientLog(System.Logger.Level.WARNING, "valkey-client.log")
}
```
