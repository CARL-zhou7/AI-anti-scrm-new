package com.aiscam.antiscam.community;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CommunityWebSearchTest {
    @Test
    void requestsRealSearchAndOnlyExposesProviderSourcesWithSafePublicUrls() throws Exception {
        var mapper = new ObjectMapper();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/search", exchange -> {
            var request = mapper.readTree(exchange.getRequestBody());
            assertTrue(request.path("parameters").path("enable_search").asBoolean());
            assertTrue(request.path("parameters").path("search_options").path("forced_search").asBoolean());
            assertTrue(request.path("input").path("messages").get(0).path("content").asText().contains("https://police.example.com/original"));
            byte[] response = """
                {"output":{"choices":[{"message":{"content":"检索材料存在日期冲突。"}}],"search_info":{"search_results":[
                {"title":"合成警方公开通报","url":"https://police.example.com/report"},
                {"title":"不应展示的内部地址","url":"http://127.0.0.1/private"}]}}}
                """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,response.length);
            exchange.getResponseBody().write(response); exchange.close();
        });
        server.start();
        try {
            var search = new CommunityWebSearch(mapper,"http://127.0.0.1:" + server.getAddress().getPort() + "/search","synthetic-key","qwen-plus");
            var result = search.search(new ContributionMergeModel.Input(1,2,"TASK_REBATE","合成案例正文",
                    List.of(new CommunityViews.Source("5","LINK","已脱敏的警方原始通报。","https://police.example.com/original")),"修改日期",List.of()));
            assertTrue(result.searched());
            assertEquals(1,result.sources().size());
            assertEquals("https://police.example.com/report",result.sources().getFirst().url());
            assertTrue(result.summary().contains("日期冲突"));
        } finally { server.stop(0); }
    }
}
