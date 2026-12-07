package com.cs6650.consistency;
import org.junit.jupiter.api.Test;
public class LeaderlessIT {
 @Test void leaderlessWindow() { new ConsistencyProbe().leaderlessWindow(); }
}
