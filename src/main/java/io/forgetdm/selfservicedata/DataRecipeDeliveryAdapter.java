package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

/** An admin-configured destination. A run is claimed before any adapter is called. */
public interface DataRecipeDeliveryAdapter {
    record DeliveryResult(String status, int acknowledged, int requested, List<Map<String, Object>> evidence,
                          String message) {}
    String destination();
    boolean available();
    List<String> targets();
    DeliveryResult deliver(JsonNode generatedReceipt, String target, String recipeRunId);
}
