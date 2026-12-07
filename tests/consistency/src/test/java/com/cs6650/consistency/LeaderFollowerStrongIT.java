package com.cs6650.consistency;
import org.junit.jupiter.api.Test;
public class LeaderFollowerStrongIT {
 @Test void leaderAfterAcknowledgement() { new ConsistencyProbe().leaderAfterAcknowledgement(); }
 @Test void followersAfterAcknowledgement() { new ConsistencyProbe().followersAfterAcknowledgement(); }
}
