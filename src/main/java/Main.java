import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.core.JsonValue;
import com.openai.models.FunctionDefinition;
import com.openai.models.FunctionParameters;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessageParam;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import com.openai.models.chat.completions.ChatCompletionTool;
import com.openai.models.chat.completions.ChatCompletionUserMessageParam;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class Main {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public static void main(String[] args) {
        if (args.length < 2 || !"-p".equals(args[0])) {
            System.err.println("Usage: program -p <prompt>");
            System.exit(1);
        }

        String prompt = args[1];

        String apiKey = System.getenv("OPENROUTER_API_KEY");
        String baseUrl = System.getenv("OPENROUTER_BASE_URL");
        if (baseUrl == null || baseUrl.isEmpty()) {
            baseUrl = "https://openrouter.ai/api/v1";
        }

        if (apiKey == null || apiKey.isEmpty()) {
            throw new RuntimeException("OPENROUTER_API_KEY is not set");
        }

        OpenAIClient client = OpenAIOkHttpClient.builder()
                .apiKey(apiKey)
                .baseUrl(baseUrl)
                .build();

        List<ChatCompletionMessageParam> messages = new ArrayList<>();
        messages.add(ChatCompletionMessageParam.ofUser(
                ChatCompletionUserMessageParam.builder()
                        .content(prompt)
                        .build()
        ));

        while (true) {
            ChatCompletion response = client.chat().completions().create(
                    ChatCompletionCreateParams.builder()
                            .model("anthropic/claude-haiku-4.5")
                            .messages(messages)
                            .addTool(buildReadToolDefinition())
                            .addTool(buildWriteToolDefinition())
                            .addTool(buildBashToolDefinition())
                            .build()
            );

            if (response.choices().isEmpty()) {
                throw new RuntimeException("no choices in response");
            }

            var choice = response.choices().get(0);
            var message = choice.message();
            messages.add(ChatCompletionMessageParam.ofAssistant(message.toParam()));

            var toolCalls = message.toolCalls().orElse(List.of());
            if (toolCalls.isEmpty()) {
                System.out.print(message.content().orElse(""));
                return;
            }

            for (var toolCall : toolCalls) {
                String toolResult = executeToolCall(toolCall.function().name(), toolCall.function().arguments());
                messages.add(ChatCompletionMessageParam.ofTool(
                        ChatCompletionToolMessageParam.builder()
                                .toolCallId(toolCall.id())
                                .content(toolResult)
                                .build()
                ));
            }
        }
    }

    private static ChatCompletionTool buildReadToolDefinition() {
        return ChatCompletionTool.builder()
                .type(JsonValue.from("function"))
                .function(FunctionDefinition.builder()
                        .name("Read")
                        .description("Read and return the contents of a file")
                        .parameters(FunctionParameters.builder()
                                .putAdditionalProperty("type", JsonValue.from("object"))
                                .putAdditionalProperty("properties", JsonValue.from(Map.of(
                                        "file_path", Map.of(
                                                "type", "string",
                                                "description", "The path to the file to read"
                                        )
                                )))
                                .putAdditionalProperty("required", JsonValue.from(List.of("file_path")))
                                .build())
                        .build())
                .build();
    }

    private static ChatCompletionTool buildWriteToolDefinition() {
        return ChatCompletionTool.builder()
                .type(JsonValue.from("function"))
                .function(FunctionDefinition.builder()
                        .name("Write")
                        .description("Write content to a file")
                        .parameters(FunctionParameters.builder()
                                .putAdditionalProperty("type", JsonValue.from("object"))
                                .putAdditionalProperty("properties", JsonValue.from(Map.of(
                                        "file_path", Map.of(
                                                "type", "string",
                                                "description", "The path of the file to write to"
                                        ),
                                        "content", Map.of(
                                                "type", "string",
                                                "description", "The content to write to the file"
                                        )
                                )))
                                .putAdditionalProperty("required", JsonValue.from(List.of("file_path", "content")))
                                .build())
                        .build())
                .build();
    }

    private static ChatCompletionTool buildBashToolDefinition() {
        return ChatCompletionTool.builder()
                .type(JsonValue.from("function"))
                .function(FunctionDefinition.builder()
                        .name("Bash")
                        .description("Execute a shell command")
                        .parameters(FunctionParameters.builder()
                                .putAdditionalProperty("type", JsonValue.from("object"))
                                .putAdditionalProperty("properties", JsonValue.from(Map.of(
                                        "command", Map.of(
                                                "type", "string",
                                                "description", "The command to execute"
                                        )
                                )))
                                .putAdditionalProperty("required", JsonValue.from(List.of("command")))
                                .build())
                        .build())
                .build();
    }

    private static String executeToolCall(String functionName, String argumentsJson) {
        if ("Read".equals(functionName)) {
            String filePath = extractFilePathFromArguments(argumentsJson);
            return readFileContents(filePath);
        }

        if ("Write".equals(functionName)) {
            var parsedArguments = parseToolArguments(argumentsJson);
            String filePath = requiredTextField(parsedArguments, "file_path");
            String content = requiredTextField(parsedArguments, "content");
            writeFileContents(filePath, content);
            return "Write successful";
        }

        if ("Bash".equals(functionName)) {
            var parsedArguments = parseToolArguments(argumentsJson);
            String command = requiredTextField(parsedArguments, "command");
            return executeBashCommand(command);
        }

        throw new RuntimeException("unsupported tool: " + functionName);
    }

    private static String extractFilePathFromArguments(String argumentsJson) {
        var node = parseToolArguments(argumentsJson);
        return requiredTextField(node, "file_path");
    }

    private static com.fasterxml.jackson.databind.JsonNode parseToolArguments(String argumentsJson) {
        try {
            return OBJECT_MAPPER.readTree(argumentsJson);
        } catch (Exception e) {
            throw new RuntimeException("invalid tool arguments JSON", e);
        }
    }

    private static String requiredTextField(com.fasterxml.jackson.databind.JsonNode node, String fieldName) {
        var value = node.get(fieldName);
        if (value == null || value.isNull()) {
            throw new RuntimeException("tool arguments missing " + fieldName);
        }
        return value.asText();
    }

    private static String readFileContents(String filePath) {
        try {
            return Files.readString(Path.of(filePath));
        } catch (IOException e) {
            throw new RuntimeException("failed to read file: " + filePath, e);
        }
    }

    private static void writeFileContents(String filePath, String content) {
        try {
            Path path = Path.of(filePath);
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(path, content);
        } catch (IOException e) {
            throw new RuntimeException("failed to write file: " + filePath, e);
        }
    }

    private static String executeBashCommand(String command) {
        ProcessBuilder processBuilder = new ProcessBuilder("bash", "-lc", command);
        processBuilder.redirectErrorStream(false);
        try {
            Process process = processBuilder.start();
            String stdout = readAll(process.getInputStream());
            String stderr = readAll(process.getErrorStream());
            int exitCode = process.waitFor();

            String combined = stdout + stderr;
            if (exitCode == 0) {
                return combined;
            }

            if (combined.isEmpty()) {
                return "Command failed with exit code " + exitCode;
            }
            return "Command failed with exit code " + exitCode + "\n" + combined;
        } catch (Exception e) {
            return "Error executing command: " + e.getMessage();
        }
    }

    private static String readAll(InputStream inputStream) throws IOException {
        return new String(inputStream.readAllBytes());
    }
}
