package com.cs6650.kv;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
public final class ProtocolJson {
    private ProtocolJson() {}
    public static ObjectMapper mapper() {
        ObjectMapper m = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
        for (var shape : new CoercionInputShape[]{CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.Boolean})
            m.coercionConfigFor(LogicalType.Textual).setCoercion(shape, CoercionAction.Fail);
        for (var shape : new CoercionInputShape[]{CoercionInputShape.Float, CoercionInputShape.String, CoercionInputShape.Boolean})
            m.coercionConfigFor(LogicalType.Integer).setCoercion(shape, CoercionAction.Fail);
        return m;
    }
}
