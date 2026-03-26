import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.core.JsonValue;
import com.openai.models.FunctionDefinition;
import com.openai.models.FunctionParameters;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionTool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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

        ChatCompletion response = client.chat().completions().create(
                ChatCompletionCreateParams.builder()
                        .model("anthropic/claude-haiku-4.5")
                        .addUserMessage(prompt)
                        .addTool(ChatCompletionTool.builder()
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
                                                .putAdditionalProperty("required", JsonValue.from(java.util.List.of("file_path")))
                                                .build())
                                        .build())
                                .build())
                        .build()
        );

        if (response.choices().isEmpty()) {
            throw new RuntimeException("no choices in response");
        }

        var message = response.choices().get(0).message();
        if (message.toolCalls().isPresent() && !message.toolCalls().get().isEmpty()) {
            var toolCall = message.toolCalls().get().get(0);
            var function = toolCall.function();
            var functionName = function.name();
            var argumentsJson = function.arguments();

            if ("Read".equals(functionName)) {
                String filePath = extractFilePathFromArguments(argumentsJson);
                System.out.print(readFileContents(filePath));
                return;
            }
        }

        System.out.print(message.content().orElse(""));
    }

    private static String extractFilePathFromArguments(String argumentsJson) {
        try {
            var node = OBJECT_MAPPER.readTree(argumentsJson);
            var filePathNode = node.get("file_path");
            if (filePathNode == null || filePathNode.isNull()) {
                throw new RuntimeException("tool arguments missing file_path");
            }

            return filePathNode.asText();
        } catch (Exception e) {
            throw new RuntimeException("invalid tool arguments JSON", e);
        }
    }

    private static String readFileContents(String filePath) {
        try {
            return Files.readString(Path.of(filePath));
        } catch (IOException e) {
            throw new RuntimeException("failed to read file: " + filePath, e);
        }
    }
}
