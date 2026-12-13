package com.lithin.sova.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lithin.sova.ai.DlqTriageService;
import com.lithin.sova.service.JobService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Streamable HTTP Model Context Protocol (MCP) server exposing Sova queue diagnostics,
 * pgvector DLQ clusters, AI failure triage, and safe replay tools via JSON-RPC 2.0.
 */
@RestController
@RequestMapping("/mcp")
public class McpController {

    private static final String PROTOCOL_VERSION = "2024-11-05";

    private final JobService jobService;
    private final DlqTriageService triageService;
    private final ObjectMapper objectMapper;

    public McpController(JobService jobService, DlqTriageService triageService, ObjectMapper objectMapper) {
        this.jobService = jobService;
        this.triageService = triageService;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    public Map<String, Object> info() {
        return Map.of(
                "name", "sova-mcp",
                "version", "1.0.0",
                "protocolVersion", PROTOCOL_VERSION,
                "transport", "streamable-http",
                "endpoint", "/mcp",
                "tools", toolDefinitions().stream().map(t -> t.get("name")).toList());
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> handleRpc(@RequestBody JsonNode request) {
        JsonNode idNode = request.get("id");
        Object id = idNode == null || idNode.isNull() ? null
                : (idNode.isNumber() ? idNode.numberValue() : idNode.asText());
        String method = request.path("method").asText("");

        if ("notifications/initialized".equals(method)) {
            return ResponseEntity.accepted().build();
        }

        return switch (method) {
            case "initialize" -> ResponseEntity.ok(rpcResult(id, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "capabilities", Map.of("tools", Map.of("listChanged", false)),
                    "serverInfo", Map.of("name", "sova-mcp", "version", "1.0.0"))));
            case "ping" -> ResponseEntity.ok(rpcResult(id, Map.of()));
            case "tools/list" -> ResponseEntity.ok(rpcResult(id, Map.of("tools", toolDefinitions())));
            case "tools/call" -> ResponseEntity.ok(rpcResult(id, callTool(request.path("params"))));
            default -> ResponseEntity.ok(rpcError(id, -32601, "Method not found: " + method));
        };
    }

    private Map<String, Object> callTool(JsonNode params) {
        String name = params.path("name").asText("");
        JsonNode args = params.path("arguments");
        try {
            Object data = switch (name) {
                case "get_queue_stats" -> jobService.stats();
                case "list_dlq_clusters" -> triageService.listClusters();
                case "get_job_attempts" -> jobService.attempts(requireUuid(args, "job_id"));
                case "triage_dead_job" -> triageService.triageDeadJob(requireUuid(args, "job_id"));
                case "replay_job" -> jobService.replay(requireUuid(args, "job_id"));
                case "replay_dlq_cluster" -> {
                    UUID clusterId = requireUuid(args, "cluster_id");
                    var replayed = triageService.replayCluster(clusterId);
                    yield Map.of("clusterId", clusterId, "replayedCount", replayed.size(), "jobs", replayed);
                }
                default -> throw new IllegalArgumentException("Unknown tool: " + name);
            };
            String text = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(data);
            return Map.of(
                    "content", List.of(Map.of("type", "text", "text", text)),
                    "isError", false);
        } catch (Exception e) {
            return Map.of(
                    "content", List.of(Map.of("type", "text", "text", "Error: " + e.getMessage())),
                    "isError", true);
        }
    }

    private static UUID requireUuid(JsonNode args, String field) {
        String raw = args.path(field).asText("");
        if (raw.isBlank()) {
            throw new IllegalArgumentException("Missing required argument: " + field);
        }
        return UUID.fromString(raw.trim());
    }

    private static Map<String, Object> rpcResult(Object id, Object result) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", id);
        resp.put("result", result);
        return resp;
    }

    private static Map<String, Object> rpcError(Object id, int code, String message) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", id);
        resp.put("error", Map.of("code", code, "message", message));
        return resp;
    }

    private static List<Map<String, Object>> toolDefinitions() {
        return List.of(
                tool("get_queue_stats",
                        "Return live job counts grouped by status (PENDING, CLAIMED, RUNNING, SUCCEEDED, DEAD).",
                        Map.of("type", "object", "properties", Map.of(), "required", List.of())),
                tool("list_dlq_clusters",
                        "List semantic DLQ failure clusters grouped via pgvector with AI root-cause diagnosis and safe_to_replay flags.",
                        Map.of("type", "object", "properties", Map.of(), "required", List.of())),
                tool("get_job_attempts",
                        "Inspect ordered execution attempt history (worker ID, duration, error trace) for a job.",
                        uuidSchema("job_id", "UUID of the job to inspect")),
                tool("triage_dead_job",
                        "Run AI root-cause triage and pgvector clustering on a DEAD job.",
                        uuidSchema("job_id", "UUID of the DEAD job to triage")),
                tool("replay_job",
                        "Reset a single DEAD job back to PENDING for immediate retry.",
                        uuidSchema("job_id", "UUID of the DEAD job to replay")),
                tool("replay_dlq_cluster",
                        "Replay all active DEAD jobs belonging to a specific DLQ failure cluster.",
                        uuidSchema("cluster_id", "UUID of the DLQ cluster to replay")));
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> inputSchema) {
        return Map.of(
                "name", name,
                "description", description,
                "inputSchema", inputSchema);
    }

    private static Map<String, Object> uuidSchema(String field, String description) {
        return Map.of(
                "type", "object",
                "properties", Map.of(field, Map.of("type", "string", "format", "uuid", "description", description)),
                "required", List.of(field));
    }
}
