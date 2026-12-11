package dev.ix1ax.main.bot;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import dev.ix1ax.main.model.UserSettings;
import dev.ix1ax.main.service.ScheduleService;

/**
 * Main Telegram bot class — thin router.
 * Updates arrive from {@link TelegramPoller}; callback handling goes to {@link CallbackRouter},
 * message sending to {@link MessageSender}, both through {@link TelegramRoutes}.
 */
@Component
public class KonyaevoBot {

    private final java.util.Map<Long, Long> pendingBroadcastMedia = new java.util.concurrent.ConcurrentHashMap<>();
    /** Кто нажал «Своя сумма» и когда: ждём число 10 минут. */
    private final java.util.Map<Long, Long> pendingDonation = new java.util.concurrent.ConcurrentHashMap<>();
    private final ChatUpdateDispatcher updates;

    private static final Logger log = LoggerFactory.getLogger(KonyaevoBot.class);

    @Value("${bot.username}")
    private String botUsername;

    private final TelegramRoutes telegram;
    private final ScheduleService scheduleService;
    private final CallbackRouter callbackRouter;
    private final MessageSender messageSender;
    private final dev.ix1ax.main.service.AdminService adminService;
    private final dev.ix1ax.main.service.DonationService donations;

    public KonyaevoBot(@Value("${bot.max-threads:16}") int maxThreads,
                       @Value("${bot.mini-app-url:}") String miniAppUrl,
                       TelegramRoutes telegram,
                       ScheduleService scheduleService,
                       CallbackRouter callbackRouter,
                       MessageSender messageSender,
                       dev.ix1ax.main.service.AdminService adminService,
                       dev.ix1ax.main.service.DonationService donations) {
        this.updates = new ChatUpdateDispatcher(Math.max(4, maxThreads));
        this.telegram = telegram;
        this.scheduleService = scheduleService;
        this.callbackRouter = callbackRouter;
        this.messageSender = messageSender;
        this.adminService = adminService;
        this.donations = donations;
        KeyboardFactory.setMiniAppUrl(miniAppUrl);
    }

    @PostConstruct
    public void init() {
        messageSender.init(telegram);
    }

    public String getBotUsername() {
        return botUsername;
    }

    public void onUpdateReceived(Update update) {
        Long chat = update.hasMyChatMember() ? update.getMyChatMember().getChat().getId() : update.hasMessage() ? update.getMessage().getChatId()
                : update.hasPreCheckoutQuery() ? update.getPreCheckoutQuery().getFrom().getId()
                : update.hasCallbackQuery() && update.getCallbackQuery().getMessage() != null ? update.getCallbackQuery().getMessage().getChatId() : null;
        updates.dispatch(chat == null ? 0 : chat, () -> processUpdate(update));
    }

    @jakarta.annotation.PreDestroy
    public void shutdownUpdates() { updates.close(); }

    private void processUpdate(Update update) {
        try {
            if (update.hasPreCheckoutQuery()) {
                donations.preCheckout(update.getPreCheckoutQuery());
            } else if (update.hasMessage() && update.getMessage().hasSuccessfulPayment()) {
                donations.paid(update.getMessage());
            } else if (update.hasMyChatMember()) {
                handleMyChatMember(update);
            } else if (update.hasMessage() && update.getMessage().hasText()) {
                handleTextMessage(update);
            } else if (update.hasMessage()) {
                handleMediaMessage(update.getMessage());
            } else if (update.hasCallbackQuery()) {
                handleCallback(update);
            }
        } catch (Exception e) {
            if (TelegramErrorClassifier.isUserBlockedError(e)) {
                log.warn("[BOT BLOCKED] Update ignored because bot is blocked by user");
            } else if (TelegramErrorClassifier.isNetworkError(e)) {
                log.warn("[NETWORK ERROR] Telegram servers unreachable: {}", e.getMessage());
            } else {
                log.error("Unhandled error processing Telegram update", e);
            }
        }
    }

    // ===== Update handlers =====

    private void handleMyChatMember(Update update) {
        var myChatMember = update.getMyChatMember();
        long chatId = myChatMember.getChat().getId();
        String userTag = myChatMember.getFrom() != null && myChatMember.getFrom().getUserName() != null
                ? "@" + myChatMember.getFrom().getUserName()
                : "chatId:" + chatId;
        String newStatus = myChatMember.getNewChatMember().getStatus();

        if ("kicked".equalsIgnoreCase(newStatus)) {
            log.warn("[BOT BLOCKED] User {} blocked the bot. Resetting session.", userTag);
            scheduleService.resetUser(chatId);
        } else if ("member".equalsIgnoreCase(newStatus)) {
            log.info("[BOT UNBLOCKED] User {} unblocked the bot.", userTag);
        }
    }

    private void handleTextMessage(Update update) {
        String text = update.getMessage().getText();
        long chatId = update.getMessage().getChatId();
        String sender = update.getMessage().getFrom() != null
                ? (update.getMessage().getFrom().getUserName() != null
                    ? "@" + update.getMessage().getFrom().getUserName()
                    : update.getMessage().getFrom().getFirstName())
                : "id:" + chatId;

        log.debug("[USER MESSAGE] ChatId: {} ({}) sent text: '{}'", chatId, sender, text);

        if (text == null || text.isBlank()) {
            return;
        }

        if (update.getMessage().getFrom() == null || update.getMessage().getFrom().getId() != chatId) return;
        scheduleService.getOrCreateUser(chatId);
        callbackRouter.recordActivity(chatId);
        String trimmed = text.trim();
        if (trimmed.startsWith("/")) callbackRouter.cancelInput(chatId);

        if (trimmed.equals("/help")) {
            pendingBroadcastMedia.remove(chatId);
            messageSender.sendDirectMessage(chatId, HelpText.forUser(adminService.isAdmin(chatId)), KeyboardFactory.buildScheduleKeyboard());
            return;
        }
        // Своя сумма поддержки: ждём число после кнопки «Своя сумма», любая команда отменяет ввод.
        Long donationAsked = pendingDonation.remove(chatId);
        if (donationAsked != null && !trimmed.startsWith("/") && System.currentTimeMillis() - donationAsked < 600000) {
            Integer stars = dev.ix1ax.main.service.DonationService.parseAmount(trimmed);
            if (stars == null) {
                pendingDonation.put(chatId, System.currentTimeMillis());
                messageSender.sendDirectMessage(chatId, "Нужно целое число от " + dev.ix1ax.main.service.DonationService.MIN + " до "
                        + dev.ix1ax.main.service.DonationService.MAX + ", например <b>150</b>. Отмена: /cancel", null);
            } else if (!donations.sendInvoice(chatId, stars)) {
                messageSender.sendDirectMessage(chatId, "Не удалось выставить счёт. Попробуйте ещё раз через минуту.", null);
            }
            return;
        }
        // Поддержка звёздами: команда, ссылка t.me/<бот>?start=donate и вопросы по оплате.
        if (trimmed.equals("/donate") || trimmed.equals("/start donate")) {
            pendingBroadcastMedia.remove(chatId);
            messageSender.sendDirectMessage(chatId, dev.ix1ax.main.service.DonationService.menuText(),
                    KeyboardFactory.buildDonateKeyboard(dev.ix1ax.main.service.DonationService.menuAmounts()));
            return;
        }
        if (trimmed.equals("/paysupport")) {
            messageSender.sendDirectMessage(chatId, dev.ix1ax.main.service.DonationService.supportText(), null);
            return;
        }
        if (trimmed.startsWith("/paysupport ")) {
            String question = trimmed.substring("/paysupport ".length()).trim();
            String forward = dev.ix1ax.main.service.DonationService.supportForward(chatId, sender, question.substring(0, Math.min(question.length(), 1500)));
            adminService.getAdminIds().forEach(admin -> messageSender.sendDirectMessage(admin, forward, null));
            messageSender.sendDirectMessage(chatId, "Спасибо, вопрос передан администратору. Ответим здесь же.", null);
            return;
        }
        if (trimmed.equals("/cancel")) {
            pendingBroadcastMedia.remove(chatId); callbackRouter.cancelInput(chatId);
            sendMainMenu(chatId); return;
        }
        if (!trimmed.equals("/broadcast")) pendingBroadcastMedia.remove(chatId);
        // Admin commands
        if (adminService.isAdmin(chatId)) {
            if (trimmed.equals("/admin")) {
                callbackRouter.sendAdminMenu(chatId);
                return;
            }
            if (trimmed.equals("/stats")) {
                callbackRouter.sendAdminStats(chatId);
                return;
            }
            if (trimmed.equals("/refresh")) {
                callbackRouter.sendAdminRefresh(chatId);
                return;
            }
            if (trimmed.equals("/broadcast")) {
                var media = BroadcastMedia.from(update.getMessage().getReplyToMessage());
                if (media != null) { previewMedia(chatId, media); return; }
                pendingBroadcastMedia.entrySet().removeIf(entry -> System.currentTimeMillis() - entry.getValue() > 600000);
                pendingBroadcastMedia.put(chatId, System.currentTimeMillis());
                String help = "<b>Рассылка сообщений</b>\n\n" +
                        "Прикрепите видео, фото, GIF или файл с подписью. На загрузку есть 10 минут. Отмена: /cancel.\n\nДля текста используйте команду:\n" +
                        "<code>/broadcast [текст сообщения]</code>\n\n" +
                        "<i>Поддерживается HTML-разметка Telegram. Перед отправкой бот покажет предпросмотр сообщения и запросит подтверждение.</i>";
                messageSender.sendDirectMessage(chatId, help, KeyboardFactory.buildAdminBackKeyboard());
                return;
            }
            if (trimmed.startsWith("/broadcast ")) {
                String broadcastContent = trimmed.substring("/broadcast ".length()).trim();
                handleBroadcastDraft(chatId, broadcastContent);
                return;
            }
        }

        if (callbackRouter.handleCustomTimeInput(chatId, trimmed)) return;

        callbackRouter.cancelInput(chatId);
        sendMainMenu(chatId);
    }

    private void handleMediaMessage(org.telegram.telegrambots.meta.api.objects.Message message) {
        long chat = message.getChatId();
        if (message.getFrom() == null || message.getFrom().getId() != chat || !adminService.isAdmin(chat)) return;
        Long waiting = pendingBroadcastMedia.remove(chat);
        if (waiting == null || System.currentTimeMillis() - waiting > 600000) return;
        if (message.getMediaGroupId() != null) {
            messageSender.sendDirectMessage(chat, "Отправьте одно видео или фото отдельно. Альбомы для рассылки пока не поддерживаются. Снова введите /broadcast.", KeyboardFactory.buildAdminBackKeyboard());
            return;
        }
        BroadcastMedia media = BroadcastMedia.from(message);
        if (media == null) {
            messageSender.sendDirectMessage(chat, "Поддерживаются видео, фото, GIF и документы. Снова введите /broadcast и прикрепите файл.", KeyboardFactory.buildAdminBackKeyboard());
            return;
        }
        previewMedia(chat, media);
    }

    private void previewMedia(long chat, BroadcastMedia media) {
        pendingBroadcastMedia.remove(chat);
        if (messageSender.sendDirectMedia(chat, media) != MessageSender.DirectSendResult.SUCCESS) {
            messageSender.sendDirectMessage(chat, "Не удалось показать медиа. Рассылка не создана. Попробуйте загрузить файл ещё раз.", KeyboardFactory.buildAdminBackKeyboard());
            return;
        }
        var draft = adminService.createMediaDraft(chat, media);
        messageSender.sendDirectMessage(chat, "<b>Предпросмотр рассылки</b>\n\nМедиа и подпись показаны выше.\nПолучателей: <b>" + adminService.getTotalRecipients() + "</b>\n\nОтправить всем пользователям?",
                KeyboardFactory.buildBroadcastConfirmKeyboard(draft.id()));
    }

    private void handleBroadcastDraft(long chatId, String broadcastContent) {
        if (broadcastContent.isBlank()) {
            messageSender.sendDirectMessage(chatId,
                    "<i>Текст рассылки не может быть пустым.</i>",
                    KeyboardFactory.buildAdminBackKeyboard());
            return;
        }

        var draft = adminService.createDraft(chatId, broadcastContent);
        long totalUsers = adminService.getTotalRecipients();

        String preview = "<b>Предпросмотр рассылки</b>\n\n" +
                "\n" +
                broadcastContent + "\n" +
                "\n\n" +
                "Получателей в базе: <b>" + totalUsers + "</b>\n\n" +
                "<i>Подтвердите отправку сообщения всем пользователям бота:</i>";

        messageSender.sendDirectMessage(chatId, preview,
                KeyboardFactory.buildBroadcastConfirmKeyboard(draft.id()));
    }

    private void handleCallback(Update update) {
        var callback = update.getCallbackQuery();
        if (callback.getMessage() != null) pendingBroadcastMedia.remove(callback.getMessage().getChatId());

        // Answer callback to remove loading indicator
        try {
            telegram.call(sender -> sender.execute(AnswerCallbackQuery.builder()
                    .callbackQueryId(callback.getId())
                    .build()));
        } catch (Exception e) {
            if (!TelegramErrorClassifier.isUserBlockedError(e)
                    && !TelegramErrorClassifier.isNetworkError(e)) {
                log.debug("Failed to answer callback: {}", e.getMessage());
            }
        }
        String data = callback.getData();
        if ("more".equals(data) && callback.getMessage() != null) {
            long chat = callback.getMessage().getChatId();
            int message = callback.getMessage().getMessageId();
            UserSettings user = scheduleService.getOrCreateUser(chat);
            // Как в CallbackRouter: нажатое сообщение становится текущим экраном, иначе кнопки «Ещё» сочтутся устаревшими.
            if (user.getMessageId() != null && user.getMessageId() != message) {
                messageSender.removeKeyboard(chat, user.getMessageId());
                user.setMessageId(message);
                scheduleService.saveUser(user);
            }
            messageSender.editMessage(chat, message, "⚙️ <b>Ещё</b>\n\nУведомления, смена расписания и справка.",
                    KeyboardFactory.buildMoreKeyboard("teacher".equals(user.getRole())));
            return;
        }
        if (data != null && data.startsWith("donate:") && callback.getMessage() != null) {
            handleDonateCallback(callback.getMessage().getChatId(), callback.getMessage().getMessageId(), data.substring("donate:".length()));
            return;
        }
        callbackRouter.route(callback);
    }

    private void handleDonateCallback(long chatId, int messageId, String value) {
        if (value.equals("custom")) {
            pendingDonation.put(chatId, System.currentTimeMillis());
            messageSender.sendDirectMessage(chatId, dev.ix1ax.main.service.DonationService.customPrompt(), null);
            return;
        }
        if (value.equals("menu")) {
            messageSender.editMessage(chatId, messageId, dev.ix1ax.main.service.DonationService.menuText(),
                    KeyboardFactory.buildDonateKeyboard(dev.ix1ax.main.service.DonationService.menuAmounts()));
            return;
        }
        try {
            int stars = Integer.parseInt(value);
            if (dev.ix1ax.main.service.DonationService.allowed(stars) && donations.sendInvoice(chatId, stars)) return;
        } catch (NumberFormatException ignored) { /* Старая кнопка или чужие данные — покажем ошибку ниже. */ }
        messageSender.sendDirectMessage(chatId, "Не удалось выставить счёт. Попробуйте ещё раз через минуту.", null);
    }

    // ===== Auto-login: send initial message based on saved user settings =====

    private void sendMainMenu(long chatId) {
        UserSettings user = scheduleService.getOrCreateUser(chatId);

        // Auto-login: if user already has a saved group or teacher, go directly to their dashboard
        if ("student".equals(user.getRole()) && user.getGroupName() != null && !user.getGroupName().isBlank()) {
            messageSender.sendNewMessage(chatId,
                    callbackRouter.getStudentActionText(user.getGroupName()),
                    KeyboardFactory.buildStudentActionsKeyboard(user.getGroupName()),
                    "student dashboard (" + user.getGroupName() + ")");
            return;
        }
        if ("teacher".equals(user.getRole()) && user.getTeacherName() != null && !user.getTeacherName().isBlank()) {
            messageSender.sendNewMessage(chatId,
                    callbackRouter.getTeacherActionText(user.getTeacherName()),
                    KeyboardFactory.buildTeacherActionsKeyboard(user.getTeacherName()),
                    "teacher dashboard (" + user.getTeacherName() + ")");
            return;
        }

        messageSender.sendNewMessage(chatId,
                callbackRouter.getMainMenuText(),
                KeyboardFactory.buildRoleKeyboard(),
                "main menu");
    }
}
