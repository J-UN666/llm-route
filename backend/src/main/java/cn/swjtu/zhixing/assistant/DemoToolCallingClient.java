package cn.swjtu.zhixing.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Emits ordinary model tool calls for the documented offline scenarios. */
@Component
@Profile("demo")
class DemoToolCallingClient implements ToolCallingClient {
    private static final Pattern MEETING_INTENT = Pattern.compile("会合|汇合|碰头");
    private static final Pattern ROUTE_DESTINATION = Pattern.compile("去|到(?!站)|终点|目的地");

    private final ObjectMapper mapper;

    DemoToolCallingClient(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public ToolCallingResponse complete(ToolCallingRequest request) {
        String input = request.messages().stream().filter(message -> message.role().equals("user"))
                .map(ToolCallingMessage::content).findFirst().orElse("");
        String text = Normalizer.normalize(input, Normalizer.Form.NFKC).replaceAll("\\s+", "");
        List<ModelToolCall> calls = new ArrayList<>();
        String origin = mentioned(text, "图书馆", "体育馆", "综合楼", "四食堂", "馨园", "土木工程实验教学中心",
                "天佑斋1号楼", "天佑斋一号楼", "天佑斋一栋", "天佑斋1栋", "天佑斋");
        String destination = mentioned(text, "天府广场", "春熙路", "成都东客站", "成都站", "宽窄巷子");
        if (MEETING_INTENT.matcher(text).find()) {
            throw new ToolCallingException(422, "DEMO_MEETING_UNAVAILABLE",
                    "双人会合需要实时地图服务。离线演示可试试从图书馆去天府广场。", false);
        }
        if (destination == null && ROUTE_DESTINATION.matcher(text).find()) {
            throw new ToolCallingException(422, "DEMO_INPUT_UNSUPPORTED",
                    "离线示例目的地为天府广场和春熙路。请选其中一个地点，或使用实时出行服务。", false);
        }
        if (origin != null) {
            calls.add(call("origin", AssistantTools.SEARCH, Map.of("keyword", origin, "scope", "CAMPUS")));
        }
        if (destination != null) {
            calls.add(call("destination", AssistantTools.SEARCH, Map.of("keyword", destination, "scope", "CITY")));
        }

        Map<String, Object> options = new HashMap<>();
        var metro = AssistantPlanner.metroPreference(text);
        if (metro != null) {
            options.put("preference", metro.name());
        } else if (text.contains("少走路") || text.contains("少步行")) {
            options.put("preference", "LESS_WALKING");
        } else if (text.contains("少换乘")) {
            options.put("preference", "FEWER_TRANSFERS");
        } else if (text.contains("推荐")) {
            options.put("preference", "RECOMMENDED");
        }
        if (text.contains("现在出发")) {
            options.put("departNow", true);
        }
        if (calls.isEmpty() && options.isEmpty() && !text.contains("重新查询")) {
            throw new ToolCallingException(422, "DEMO_INPUT_UNSUPPORTED",
                    "离线演示请试试“从图书馆去天府广场，少走路”，再说“改去春熙路”。", false);
        }
        calls.add(call("journey", AssistantTools.PLAN, options));
        return new ToolCallingResponse(null, calls);
    }

    private ModelToolCall call(String id, String name, Map<String, Object> arguments) {
        return new ModelToolCall("demo-" + id, name, mapper.valueToTree(arguments).toString());
    }

    private static String mentioned(String text, String... names) {
        for (String name : names) {
            if (text.contains(name)) {
                return name;
            }
        }
        return null;
    }
}
