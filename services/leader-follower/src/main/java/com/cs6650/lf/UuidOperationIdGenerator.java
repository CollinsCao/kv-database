package com.cs6650.lf;

import java.util.UUID;
import org.springframework.stereotype.Component;

/** Default operation ID generator; UUID format is an implementation choice. */
@Component
public class UuidOperationIdGenerator implements OperationIdGenerator {
    @Override
    public String newOperationId() {
        return UUID.randomUUID().toString();
    }
}
