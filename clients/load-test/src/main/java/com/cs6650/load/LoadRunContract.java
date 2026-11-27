package com.cs6650.load;
import java.nio.file.Path;
/** Implementation must execute an experiment and write the agreed artifacts. */
public interface LoadRunContract {
    void run(String configuration, int writePercent, int requests, int threads, int hotKeys, long seed, Path output);
}
