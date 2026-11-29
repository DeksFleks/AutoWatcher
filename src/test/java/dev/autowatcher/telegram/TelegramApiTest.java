package dev.autowatcher.telegram;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class TelegramApiTest {
    @Test void listingUsesHtmlAndInlineKeyboard() {
        var api = spy(new TelegramApi(null, new ObjectMapper()));
        Map<String, Object> expected = Map.of(
            "chat_id", "123", "text", "<b>Ford</b>", "parse_mode", "HTML",
            "link_preview_options", Map.of("is_disabled", true),
            "reply_markup", Map.of("inline_keyboard", List.of(List.of(
                Map.of("text", "Открыть ↗", "url", "https://auto.ru/cars/12345")))));
        doReturn(new ObjectMapper().createObjectNode()).when(api).call("sendMessage", expected);

        api.sendCard("123", "<b>Ford</b>", "Открыть ↗", URI.create("https://auto.ru/cars/12345"));

        verify(api).call("sendMessage", expected);
    }

    @Test void botRateLimitAlsoPausesCommandReplies() {
        var api = spy(new TelegramApi(null, new ObjectMapper()));
        doThrow(new TelegramApi.Failure("TELEGRAM_429", 60)).when(api).call(eq("sendMessage"), anyMap());
        assertThrows(TelegramApi.Failure.class, () ->
            api.sendCard("123", "<b>Ford</b>", "Открыть ↗", URI.create("https://auto.ru/cars/12345")));
        assertTrue(api.isCoolingDown());
        assertThrows(TelegramApi.Failure.class, () -> api.send("123", "Reply"));
        verify(api, times(1)).call(eq("sendMessage"), anyMap());
    }
}
