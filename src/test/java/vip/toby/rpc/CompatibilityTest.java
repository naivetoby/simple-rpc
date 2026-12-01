package vip.toby.rpc;

import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.Test;
import org.springframework.core.type.AnnotationMetadata;
import vip.toby.rpc.annotation.EnableSimpleRpc;
import vip.toby.rpc.client.RpcClientConfigurerRegistrar;
import vip.toby.rpc.config.RpcDeferredImportSelector;
import vip.toby.rpc.entity.*;
import vip.toby.rpc.util.RpcUtil;

import static org.junit.jupiter.api.Assertions.*;

class CompatibilityTest {
    @EnableSimpleRpc(mode = RpcMode.RPC_CLIENT_CONFIGURER)
    static class ManualClientOnly {}

    @Test void selectingManualClientsDoesNotEnableServerOrPackageScanner() {
        assertArrayEquals(new String[]{RpcClientConfigurerRegistrar.class.getName()},
                new RpcDeferredImportSelector().selectImports(AnnotationMetadata.introspect(ManualClientOnly.class)));
    }

    @Test void currentAndLegacyResultsKeepTheirWireKeys() {
        var ok = R.okResult(5);
        assertEquals(JSONObject.of("code", 0, "msg", "ok", "data", 5), ok.toJSON());
        assertEquals(JSONObject.of("status", 1, "message", "ok", "result", 5), ok.toJSONV1());
        var error = R.failMessage("bad {}", "input").detail("reason");
        assertEquals(JSONObject.of("code", 1, "msg", "bad input", "det", "reason"), error.toJSON());
        assertEquals(JSONObject.of("status", 0, "message", "bad input", "errorCode", 0), error.toJSONV1());
        assertEquals(RpcStatus.FAIL, RpcStatus.of(123456));
    }

    @Test void slowCallsExceedSixtyPercentOfTheirBudget() {
        assertFalse(RpcUtil.isSlowCall(1800, 3000));
        assertTrue(RpcUtil.isSlowCall(1801, 3000));
        assertFalse(RpcUtil.isSlowCall(900, 1500));
        assertTrue(RpcUtil.isSlowCall(901, 1500));
    }
}
