package com.cs6650.consistency;
import org.junit.jupiter.api.Test;
public class LeaderFollowerWeakIT {
 @Test void weakFollowerWindow() { new ConsistencyProbe().weakFollowerWindow(); }
}
