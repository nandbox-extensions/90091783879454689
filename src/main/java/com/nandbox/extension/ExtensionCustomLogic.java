package com.nandbox.extension;

import com.nandbox.bots.api.Nandbox;
import com.nandbox.bots.api.NandboxClient;
import com.nandbox.bots.api.data.*;
import com.nandbox.bots.api.inmessages.*;
import com.nandbox.bots.api.outmessages.*;
import com.nandbox.bots.api.util.*;
import com.nandbox.bots.api.test.*;
import com.nandbox.extension.ExtensionAdapter;

import java.io.FileInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import net.minidev.json.JSONArray;
import net.minidev.json.JSONObject;

public class ExtensionCustomLogic extends ExtensionAdapter {

    private Nandbox.Api api;

    private static final String ABOUT_TEXT = "SkillHub provides practical workshops and professional training in software development, data analysis, artificial intelligence, business, and marketing.";

    // Simple in-memory persistence (best-effort). For production, connect DatabaseService.
    private final Map<String, CustomerProfile> profilesByUserId = new HashMap<String, CustomerProfile>();
    private final Map<String, Booking> bookingsByBookingNo = new HashMap<String, Booking>();
    private final Map<String, List<String>> bookingNosByUserId = new HashMap<String, List<String>>();
    private final Map<String, Membership> membershipByUserId = new HashMap<String, Membership>();
    private final Map<String, SupportTicket> ticketsByTicketNo = new HashMap<String, SupportTicket>();

    private final Map<String, Workshop> workshopsById = new HashMap<String, Workshop>();

    // Conversation state
    private final Map<String, UserState> stateByUserId = new HashMap<String, UserState>();

    private static final String MAIN_MENU_TEXT = "Welcome to SkillHub. How can I help you today?\n\nChoose an option:";

    private static final String CATEGORY_SOFTWARE = "Software Development";
    private static final String CATEGORY_DATA = "Data Analysis";
    private static final String CATEGORY_AI = "Artificial Intelligence";
    private static final String CATEGORY_BUSINESS = "Business and Marketing";

    private static final String STATUS_PENDING_PAYMENT = "WAITING_FOR_PAYMENT";
    private static final String STATUS_CONFIRMED = "CONFIRMED";
    private static final String STATUS_CANCELLED = "CANCELLED";

    private static final String PAY_REASON_BOOKING = "BOOKING";
    private static final String PAY_REASON_MEMBERSHIP = "MEMBERSHIP";

    public static void main(String[] args) throws Exception {
        String TOKEN = "";
        Properties properties = new Properties();
        FileInputStream input = null;

        try {
            input = new FileInputStream("config.properties");
            properties.load(input);
            TOKEN = properties.getProperty("Token");
        } catch (IOException e) {
            e.printStackTrace();
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (IOException e) {
                }
            }
        }

        NandboxClient client = NandboxClient.get();
        client.connect(TOKEN, new ExtensionCustomLogic());
    }

    @Override
    public void onConnect(Nandbox.Api api) {
        this.api = api;
        initWorkshops();
    }

    @Override
    public void onReceive(IncomingMessage incomingMsg) {
        if (incomingMsg == null) {
            return;
        }
        if (incomingMsg.getText() == null) {
            return;
        }

        String text = incomingMsg.getText();
        String appId = incomingMsg.getAppId();

        String chatId = null;
        if (incomingMsg.getChat() != null) {
            chatId = incomingMsg.getChat().getId();
        }
        String userId = null;
        if (incomingMsg.getFrom() != null) {
            userId = incomingMsg.getFrom().getId();
        }
        Integer chatSettings = incomingMsg.getChatSettings();

        if (chatId == null || userId == null) {
            return;
        }

        String trimmed = text == null ? "" : text.trim();

        if (trimmed.length() == 0) {
            sendText(chatId, userId, appId, chatSettings, "Please type an option or use the buttons.");
            return;
        }

        // Global commands
        if (equalsAny(trimmed, new String[] { "/start", "start", "menu", "main menu", "home" })) {
            resetState(userId);
            sendMainMenu(chatId, userId, appId, chatSettings);
            return;
        }
        if (equalsAny(trimmed, new String[] { "back", "go back" })) {
            handleBack(chatId, userId, appId, chatSettings);
            return;
        }

        UserState st = getState(userId);

        if (st.mode != null && st.mode.length() > 0) {
            // Handle expected free-text inputs
            if ("CAPTURE_NAME".equals(st.mode)) {
                handleCaptureName(chatId, userId, appId, chatSettings, trimmed);
                return;
            }
            if ("CAPTURE_MOBILE".equals(st.mode)) {
                handleCaptureMobile(chatId, userId, appId, chatSettings, trimmed);
                return;
            }
            if ("CAPTURE_EMAIL".equals(st.mode)) {
                handleCaptureEmail(chatId, userId, appId, chatSettings, trimmed);
                return;
            }
            if ("SUPPORT_MESSAGE".equals(st.mode)) {
                handleSupportMessage(chatId, userId, appId, chatSettings, trimmed);
                return;
            }
        }

        // Fallback guidance
        sendText(chatId, userId, appId, chatSettings, "Please use the menu buttons. You can also type 'menu' to return to the main menu.");
    }

    @Override
    public void onReceive(JSONObject jsonObject) {
        // Raw menu callback contract (more compatible across SDK versions)
        if (jsonObject == null) {
            return;
        }

        String method = String.valueOf(jsonObject.get("method"));
        if (!"menuCallback".equals(method)) {
            return;
        }

        Object fromObj = jsonObject.get("from");
        if (!(fromObj instanceof JSONObject)) {
            return;
        }
        JSONObject from = (JSONObject) fromObj;
        String userId = String.valueOf(from.get("id"));

        String appId = String.valueOf(jsonObject.get("app_id"));
        String actionCallback = String.valueOf(jsonObject.get("current_cell_callback"));

        // In this bot we rely on callback only; menu_id/cells are not required.
        if (userId == null || userId.length() == 0) {
            return;
        }

        // Use userId as chatId for direct chat flows in this runtime.
        // (If your deployment provides chat_id in another field, adjust accordingly.)
        String chatId = userId;
        Integer chatSettings = null;

        if (actionCallback == null || actionCallback.length() == 0) {
            sendText(chatId, userId, appId, chatSettings, "Sorry, I couldn't understand that selection.");
            return;
        }

        handleCallback(chatId, userId, appId, chatSettings, actionCallback);
    }

    private void handleCallback(String chatId, String userId, String appId, Integer chatSettings, String callbackId) {
        if ("browse_workshops".equals(callbackId)) {
            resetState(userId);
            sendCategories(chatId, userId, appId, chatSettings);
            return;
        }

        if ("my_bookings".equals(callbackId)) {
            resetState(userId);
            sendMyBookings(chatId, userId, appId, chatSettings);
            return;
        }

        if ("membership_plans".equals(callbackId)) {
            resetState(userId);
            sendMembershipPlans(chatId, userId, appId, chatSettings);
            return;
        }

        if ("contact_support".equals(callbackId)) {
            resetState(userId);
            sendSupportTopics(chatId, userId, appId, chatSettings);
            return;
        }

        if ("about_skillhub".equals(callbackId)) {
            resetState(userId);
            sendText(chatId, userId, appId, chatSettings, ABOUT_TEXT + "\n\nType 'menu' to return to the main menu.");
            return;
        }

        // Categories
        if (startsWith(callbackId, "cat:")) {
            String category = callbackId.substring("cat:".length());
            resetState(userId);
            sendWorkshopsInCategory(chatId, userId, appId, chatSettings, category);
            return;
        }

        // Workshop selection
        if (startsWith(callbackId, "ws:")) {
            String workshopId = callbackId.substring("ws:".length());
            resetState(userId);
            sendWorkshopDetails(chatId, userId, appId, chatSettings, workshopId);
            return;
        }

        // Begin booking
        if (startsWith(callbackId, "book:")) {
            String workshopId = callbackId.substring("book:".length());
            beginBooking(chatId, userId, appId, chatSettings, workshopId);
            return;
        }

        // Confirm booking creation (save booking then show payment options)
        if (startsWith(callbackId, "confirm_booking:")) {
            String workshopId = callbackId.substring("confirm_booking:".length());
            confirmBookingCreate(chatId, userId, appId, chatSettings, workshopId);
            return;
        }

        // Booking actions from My Bookings
        if (startsWith(callbackId, "bk_pay:")) {
            String bookingNo = callbackId.substring("bk_pay:".length());
            beginPaymentForBooking(chatId, userId, appId, chatSettings, bookingNo);
            return;
        }
        if (startsWith(callbackId, "bk_cancel:")) {
            String bookingNo = callbackId.substring("bk_cancel:".length());
            cancelBooking(chatId, userId, appId, chatSettings, bookingNo);
            return;
        }
        if (startsWith(callbackId, "bk_details:")) {
            String bookingNo = callbackId.substring("bk_details:".length());
            sendBookingDetails(chatId, userId, appId, chatSettings, bookingNo);
            return;
        }
        if (startsWith(callbackId, "bk_support:")) {
            String bookingNo = callbackId.substring("bk_support:".length());
            beginSupportFromBooking(chatId, userId, appId, chatSettings, bookingNo);
            return;
        }

        // Payment simulation callbacks
        if (startsWith(callbackId, "pay_success:")) {
            handlePaymentResult(chatId, userId, appId, chatSettings, callbackId.substring("pay_success:".length()), true);
            return;
        }
        if (startsWith(callbackId, "pay_fail:")) {
            handlePaymentResult(chatId, userId, appId, chatSettings, callbackId.substring("pay_fail:".length()), false);
            return;
        }
        if (startsWith(callbackId, "pay_cancel:")) {
            handlePaymentCancel(chatId, userId, appId, chatSettings, callbackId.substring("pay_cancel:".length()));
            return;
        }

        // Membership
        if (startsWith(callbackId, "plan:")) {
            String planId = callbackId.substring("plan:".length());
            resetState(userId);
            sendMembershipPlanDetails(chatId, userId, appId, chatSettings, planId);
            return;
        }
        if (startsWith(callbackId, "confirm_plan:")) {
            String planId = callbackId.substring("confirm_plan:".length());
            confirmMembershipPurchase(chatId, userId, appId, chatSettings, planId);
            return;
        }

        // Support topics
        if (startsWith(callbackId, "support_topic:")) {
            String topic = callbackId.substring("support_topic:".length());
            beginSupport(chatId, userId, appId, chatSettings, topic);
            return;
        }

        if ("main_menu".equals(callbackId)) {
            resetState(userId);
            sendMainMenu(chatId, userId, appId, chatSettings);
            return;
        }

        if ("back".equals(callbackId)) {
            handleBack(chatId, userId, appId, chatSettings);
            return;
        }

        sendText(chatId, userId, appId, chatSettings, "Sorry, I couldn't understand that selection. Type 'menu' to return to the main menu.");
    }

    // ---------------------- Menus / Messages ----------------------

    private void sendMainMenu(String chatId, String userId, String appId, Integer chatSettings) {
        String msg = MAIN_MENU_TEXT + "\n\n" +
                "1) Browse Workshops\n" +
                "2) My Bookings\n" +
                "3) Membership Plans\n" +
                "4) Contact Support\n" +
                "5) About SkillHub\n\n" +
                "Tip: use the bottom menu buttons.";
        sendText(chatId, userId, appId, chatSettings, msg);
    }

    private void sendCategories(String chatId, String userId, String appId, Integer chatSettings) {
        String msg = "Browse workshops by category:\n\n" +
                "- " + CATEGORY_SOFTWARE + "\n" +
                "- " + CATEGORY_DATA + "\n" +
                "- " + CATEGORY_AI + "\n" +
                "- " + CATEGORY_BUSINESS + "\n\n" +
                "Use the menu buttons to pick a category, or type 'menu' to return.";
        sendText(chatId, userId, appId, chatSettings, msg);
    }

    private void sendWorkshopsInCategory(String chatId, String userId, String appId, Integer chatSettings, String category) {
        List<Workshop> list = listWorkshopsByCategory(category);
        if (list.size() == 0) {
            sendText(chatId, userId, appId, chatSettings, "No workshops found in this category right now. Type 'menu' to return.");
            return;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Workshops in: ").append(category).append("\n\n");
        for (int i = 0; i < list.size(); i++) {
            Workshop w = list.get(i);
            sb.append("- ").append(w.name).append(" (Seats: ").append(getAvailableSeats(w.id)).append(")\n");
        }
        sb.append("\nSelect a workshop from the menu buttons.");
        sendText(chatId, userId, appId, chatSettings, sb.toString());
    }

    private void sendWorkshopDetails(String chatId, String userId, String appId, Integer chatSettings, String workshopId) {
        Workshop w = workshopsById.get(workshopId);
        if (w == null) {
            sendText(chatId, userId, appId, chatSettings, "Sorry, I couldn't find this workshop.");
            return;
        }
        sendText(chatId, userId, appId, chatSettings, formatWorkshopDetails(w) + "\n\nUse the menu button 'Book a Seat' to continue.");
    }

    private void sendMyBookings(String chatId, String userId, String appId, Integer chatSettings) {
        List<Booking> userBookings = getBookingsForUser(userId);

        if (userBookings.size() == 0) {
            sendText(chatId, userId, appId, chatSettings, "You have no bookings yet. Use 'Browse Workshops' to get started.");
            return;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Your bookings:\n\n");
        appendBookingsGroup(sb, userBookings, STATUS_CONFIRMED, "Confirmed");
        appendBookingsGroup(sb, userBookings, STATUS_PENDING_PAYMENT, "Waiting for Payment");
        appendBookingsGroup(sb, userBookings, STATUS_CANCELLED, "Cancelled");
        sb.append("Use the booking action buttons in the menu (Pay / Details / Cancel).\n");
        sendText(chatId, userId, appId, chatSettings, sb.toString());
    }

    private void sendMembershipPlans(String chatId, String userId, String appId, Integer chatSettings) {
        Membership current = membershipByUserId.get(userId);
        String header = "Membership Plans:\n\n" +
                "- Monthly Learning Pass (29 USD)\n" +
                "- Annual Learning Pass (249 USD)\n\n";
        if (current != null && current.active) {
            header += "Your current membership: " + current.planName + " (Active)\n\n";
        }
        header += "Use the menu buttons to view and purchase a plan.";
        sendText(chatId, userId, appId, chatSettings, header);
    }

    private void sendMembershipPlanDetails(String chatId, String userId, String appId, Integer chatSettings, String planId) {
        MembershipPlan plan = getPlan(planId);
        if (plan == null) {
            sendText(chatId, userId, appId, chatSettings, "Sorry, I couldn't find that plan.");
            return;
        }
        sendText(chatId, userId, appId, chatSettings, planToText(plan) + "\n\nUse the menu button 'Confirm & Pay' to continue.");
    }

    private void sendSupportTopics(String chatId, String userId, String appId, Integer chatSettings) {
        String msg = "Contact Support: choose a topic from the menu buttons:\n\n" +
                "- Booking Problem\n" +
                "- Payment Problem\n" +
                "- Workshop Information\n" +
                "- Membership Problem\n" +
                "- Other";
        sendText(chatId, userId, appId, chatSettings, msg);
    }

    // ---------------------- Booking flow ----------------------

    private void beginBooking(String chatId, String userId, String appId, Integer chatSettings, String workshopId) {
        Workshop w = workshopsById.get(workshopId);
        if (w == null) {
            sendText(chatId, userId, appId, chatSettings, "Sorry, I couldn't find this workshop. Please try again.");
            return;
        }

        Booking existing = findExistingBooking(userId, workshopId);
        if (existing != null && !STATUS_CANCELLED.equals(existing.status)) {
            if (STATUS_PENDING_PAYMENT.equals(existing.status)) {
                sendText(chatId, userId, appId, chatSettings, "You already booked this workshop (" + existing.bookingNo + ") and it's waiting for payment. Go to My Bookings to complete payment.");
            } else {
                sendText(chatId, userId, appId, chatSettings, "You already have a confirmed booking for this workshop (" + existing.bookingNo + ").");
            }
            return;
        }

        int available = getAvailableSeats(workshopId);
        if (available <= 0) {
            sendText(chatId, userId, appId, chatSettings, "No seats are available for this workshop right now.");
            return;
        }

        CustomerProfile p = profilesByUserId.get(userId);
        if (p == null || !p.isComplete()) {
            UserState st = getState(userId);
            st.mode = "CAPTURE_NAME";
            st.pendingWorkshopId = workshopId;
            sendText(chatId, userId, appId, chatSettings, "Before we book your first seat, please tell me your full name.");
            return;
        }

        sendBookingSummary(chatId, userId, appId, chatSettings, w, p, available);
    }

    private void sendBookingSummary(String chatId, String userId, String appId, Integer chatSettings, Workshop w, CustomerProfile p, int availableSeats) {
        String summary = "Booking Summary:\n\n" +
                "Workshop: " + w.name + "\n" +
                "Date & time: " + w.date + " at " + w.time + "\n" +
                "Duration: " + w.duration + "\n" +
                "Instructor: " + w.instructor + "\n" +
                "Location: " + w.location + "\n" +
                "Price: " + money(w.priceUsd) + " USD\n" +
                "Available seats: " + availableSeats + "\n\n" +
                "Booked for: " + p.fullName + "\n" +
                "Mobile: " + p.mobile + "\n" +
                "Email: " + p.email + "\n\n" +
                "Please use the menu button 'Confirm' to confirm this booking.";

        sendText(chatId, userId, appId, chatSettings, summary);
    }

    private void confirmBookingCreate(String chatId, String userId, String appId, Integer chatSettings, String workshopId) {
        Workshop w = workshopsById.get(workshopId);
        if (w == null) {
            sendText(chatId, userId, appId, chatSettings, "Booking could not be saved because the workshop was not found. Please try again.");
            return;
        }

        CustomerProfile p = profilesByUserId.get(userId);
        if (p == null || !p.isComplete()) {
            sendText(chatId, userId, appId, chatSettings, "Please complete your profile first. Type 'menu' and try again.");
            return;
        }

        Booking existing = findExistingBooking(userId, workshopId);
        if (existing != null && !STATUS_CANCELLED.equals(existing.status)) {
            sendText(chatId, userId, appId, chatSettings, "Booking already exists for this workshop (" + existing.bookingNo + ").");
            return;
        }

        if (getAvailableSeats(workshopId) <= 0) {
            sendText(chatId, userId, appId, chatSettings, "No seats are available for this workshop right now.");
            return;
        }

        Booking b = new Booking();
        b.bookingNo = generateBookingNo();
        b.userId = userId;
        b.workshopId = workshopId;
        b.workshopName = w.name;
        b.date = w.date;
        b.time = w.time;
        b.location = w.location;
        b.amountUsd = w.priceUsd;
        b.status = STATUS_PENDING_PAYMENT;
        b.createdAtMs = System.currentTimeMillis();

        try {
            bookingsByBookingNo.put(b.bookingNo, b);
            List<String> list = bookingNosByUserId.get(userId);
            if (list == null) {
                list = new ArrayList<String>();
                bookingNosByUserId.put(userId, list);
            }
            list.add(b.bookingNo);
        } catch (Exception e) {
            sendText(chatId, userId, appId, chatSettings, "Booking could not be saved. Please try again or contact support.");
            return;
        }

        String msg = "Your booking was saved and is waiting for payment.\n\n" +
                "Booking number: " + b.bookingNo + "\n" +
                "Workshop: " + b.workshopName + "\n" +
                "Date & time: " + b.date + " at " + b.time + "\n" +
                "Amount to pay: " + money(b.amountUsd) + " USD\n\n" +
                "Go to My Bookings to complete payment.";

        sendText(chatId, userId, appId, chatSettings, msg);
    }

    private void beginPaymentForBooking(String chatId, String userId, String appId, Integer chatSettings, String bookingNo) {
        Booking b = bookingsByBookingNo.get(bookingNo);
        if (b == null || !userId.equals(b.userId)) {
            sendText(chatId, userId, appId, chatSettings, "Sorry, I couldn't find that booking.");
            return;
        }
        if (STATUS_CANCELLED.equals(b.status)) {
            sendText(chatId, userId, appId, chatSettings, "This booking is cancelled and cannot be paid.");
            return;
        }
        if (STATUS_CONFIRMED.equals(b.status)) {
            sendText(chatId, userId, appId, chatSettings, "This booking is already confirmed.");
            return;
        }

        if (getAvailableSeats(b.workshopId) <= 0) {
            sendText(chatId, userId, appId, chatSettings, "No seats are available anymore for this workshop. You can cancel the booking or contact support.");
            return;
        }

        PaymentContext ctx = new PaymentContext();
        ctx.reason = PAY_REASON_BOOKING;
        ctx.bookingNo = b.bookingNo;
        ctx.amountUsd = b.amountUsd;
        ctx.currency = "USD";
        ctx.reference = generatePaymentReference();

        UserState st = getState(userId);
        st.lastPaymentContext = ctx;

        String msg = "Payment for booking " + b.bookingNo + ":\n" +
                "Amount: " + money(b.amountUsd) + " USD\n\n" +
                "Use the menu buttons to simulate payment: Success / Failed / Cancel.";

        sendText(chatId, userId, appId, chatSettings, msg);
    }

    private void handlePaymentResult(String chatId, String userId, String appId, Integer chatSettings, String encodedCtx, boolean success) {
        PaymentContext ctx = decodePay(encodedCtx);
        if (ctx == null) {
            sendText(chatId, userId, appId, chatSettings, "Payment failed: invalid payment context. Please try again.");
            return;
        }

        if (PAY_REASON_BOOKING.equals(ctx.reason)) {
            Booking b = bookingsByBookingNo.get(ctx.bookingNo);
            if (b == null || !userId.equals(b.userId)) {
                sendText(chatId, userId, appId, chatSettings, "Sorry, I couldn't find this booking.");
                return;
            }
            if (!STATUS_PENDING_PAYMENT.equals(b.status)) {
                sendText(chatId, userId, appId, chatSettings, "This booking is not waiting for payment.");
                return;
            }

            if (!success) {
                sendText(chatId, userId, appId, chatSettings, "Payment failed. Your booking is still waiting for payment. You can try again later from My Bookings.");
                return;
            }

            if (getAvailableSeats(b.workshopId) <= 0) {
                sendText(chatId, userId, appId, chatSettings, "Payment succeeded but no seats are available anymore. Please contact support with your booking number.");
                return;
            }

            b.status = STATUS_CONFIRMED;
            b.paymentReference = ctx.reference;
            b.paidAmountUsd = b.amountUsd;
            b.paidAtMs = System.currentTimeMillis();

            String confirmation = "Booking Confirmed ✅\n\n" +
                    "Booking number: " + b.bookingNo + "\n" +
                    "Workshop: " + b.workshopName + "\n" +
                    "Date & time: " + b.date + " at " + b.time + "\n" +
                    "Location: " + b.location + "\n" +
                    "Amount paid: " + money(b.paidAmountUsd) + " USD\n" +
                    "Payment reference: " + b.paymentReference + "\n" +
                    "Booking status: " + b.status;

            sendText(chatId, userId, appId, chatSettings, confirmation);
            return;
        }

        if (PAY_REASON_MEMBERSHIP.equals(ctx.reason)) {
            if (!success) {
                sendText(chatId, userId, appId, chatSettings, "Payment failed. Your membership was not activated. You can try again.");
                return;
            }

            MembershipPlan plan = getPlan(ctx.planId);
            if (plan == null) {
                sendText(chatId, userId, appId, chatSettings, "Payment succeeded but plan was not found. Please contact support.");
                return;
            }

            Membership m = new Membership();
            m.userId = userId;
            m.planId = plan.id;
            m.planName = plan.name;
            m.active = true;
            m.paymentReference = ctx.reference;
            m.paidAmountUsd = plan.priceUsd;
            m.currency = "USD";
            m.activatedAtMs = System.currentTimeMillis();
            membershipByUserId.put(userId, m);

            String msg = "Membership Active ✅\n\n" +
                    "Plan: " + m.planName + "\n" +
                    "Amount paid: " + money(m.paidAmountUsd) + " USD\n" +
                    "Payment reference: " + m.paymentReference;

            sendText(chatId, userId, appId, chatSettings, msg);
            return;
        }

        sendText(chatId, userId, appId, chatSettings, "Unsupported payment type.");
    }

    private void handlePaymentCancel(String chatId, String userId, String appId, Integer chatSettings, String encodedCtx) {
        PaymentContext ctx = decodePay(encodedCtx);
        if (ctx == null) {
            sendText(chatId, userId, appId, chatSettings, "Payment cancelled.");
            return;
        }

        if (PAY_REASON_BOOKING.equals(ctx.reason)) {
            Booking b = bookingsByBookingNo.get(ctx.bookingNo);
            if (b != null && userId.equals(b.userId) && STATUS_PENDING_PAYMENT.equals(b.status)) {
                sendText(chatId, userId, appId, chatSettings, "Payment cancelled. Your booking is still waiting for payment.");
                return;
            }
        }

        if (PAY_REASON_MEMBERSHIP.equals(ctx.reason)) {
            sendText(chatId, userId, appId, chatSettings, "Payment cancelled. Your membership was not activated.");
            return;
        }

        sendText(chatId, userId, appId, chatSettings, "Payment cancelled.");
    }

    private void cancelBooking(String chatId, String userId, String appId, Integer chatSettings, String bookingNo) {
        Booking b = bookingsByBookingNo.get(bookingNo);
        if (b == null || !userId.equals(b.userId)) {
            sendText(chatId, userId, appId, chatSettings, "Sorry, I couldn't find that booking.");
            return;
        }

        if (STATUS_CANCELLED.equals(b.status)) {
            sendText(chatId, userId, appId, chatSettings, "This booking is already cancelled.");
            return;
        }

        boolean allowed = isCancellationAllowed(b);
        if (!allowed) {
            sendText(chatId, userId, appId, chatSettings, "Cancellation is not allowed for this booking at this time. If you need help, please contact support.");
            return;
        }

        b.status = STATUS_CANCELLED;
        b.cancelledAtMs = System.currentTimeMillis();

        String msg = "Booking cancelled ✅\n\n" +
                "Booking number: " + b.bookingNo + "\n" +
                "Workshop: " + b.workshopName + "\n" +
                "Status: " + b.status + "\n\n";

        if (b.paymentReference != null && b.paymentReference.length() > 0) {
            msg += "Note: If you already paid, any refund will follow SkillHub’s refund policy. I can’t confirm a refund unless it’s approved and processed by the academy.";
        }

        sendText(chatId, userId, appId, chatSettings, msg);
    }

    private void sendBookingDetails(String chatId, String userId, String appId, Integer chatSettings, String bookingNo) {
        Booking b = bookingsByBookingNo.get(bookingNo);
        if (b == null || !userId.equals(b.userId)) {
            sendText(chatId, userId, appId, chatSettings, "Sorry, I couldn't find that booking.");
            return;
        }

        String msg = "Booking Details:\n\n" +
                "Booking number: " + b.bookingNo + "\n" +
                "Workshop: " + b.workshopName + "\n" +
                "Date & time: " + b.date + " at " + b.time + "\n" +
                "Location: " + b.location + "\n" +
                "Amount: " + money(b.amountUsd) + " USD\n" +
                "Status: " + b.status + "\n";

        if (b.paymentReference != null && b.paymentReference.length() > 0) {
            msg += "Payment reference: " + b.paymentReference + "\n";
            msg += "Paid amount: " + money(b.paidAmountUsd) + " USD\n";
        }

        sendText(chatId, userId, appId, chatSettings, msg);
    }

    // ---------------------- Profile capture ----------------------

    private void handleCaptureName(String chatId, String userId, String appId, Integer chatSettings, String name) {
        if (name.length() < 3) {
            sendText(chatId, userId, appId, chatSettings, "Please enter your full name (at least 3 characters).");
            return;
        }
        CustomerProfile p = profilesByUserId.get(userId);
        if (p == null) {
            p = new CustomerProfile();
            profilesByUserId.put(userId, p);
        }
        p.fullName = name;
        UserState st = getState(userId);
        st.mode = "CAPTURE_MOBILE";
        sendText(chatId, userId, appId, chatSettings, "Thanks, " + safeFirstName(name) + ". What is your mobile number?");
    }

    private void handleCaptureMobile(String chatId, String userId, String appId, Integer chatSettings, String mobile) {
        String cleaned = cleanMobile(mobile);
        if (cleaned.length() < 8) {
            sendText(chatId, userId, appId, chatSettings, "Please enter a valid mobile number.");
            return;
        }
        CustomerProfile p = profilesByUserId.get(userId);
        if (p == null) {
            p = new CustomerProfile();
            profilesByUserId.put(userId, p);
        }
        p.mobile = cleaned;
        UserState st = getState(userId);
        st.mode = "CAPTURE_EMAIL";
        sendText(chatId, userId, appId, chatSettings, "Great. What is your email address?");
    }

    private void handleCaptureEmail(String chatId, String userId, String appId, Integer chatSettings, String email) {
        if (!looksLikeEmail(email)) {
            sendText(chatId, userId, appId, chatSettings, "Please enter a valid email address (example: name@example.com).");
            return;
        }
        CustomerProfile p = profilesByUserId.get(userId);
        if (p == null) {
            p = new CustomerProfile();
            profilesByUserId.put(userId, p);
        }
        p.email = email;

        UserState st = getState(userId);
        String pendingWorkshopId = st.pendingWorkshopId;
        st.mode = "";
        st.pendingWorkshopId = "";

        sendText(chatId, userId, appId, chatSettings, "Perfect. Your details are saved for future bookings.");

        if (pendingWorkshopId != null && pendingWorkshopId.length() > 0) {
            beginBooking(chatId, userId, appId, chatSettings, pendingWorkshopId);
        } else {
            sendMainMenu(chatId, userId, appId, chatSettings);
        }
    }

    // ---------------------- Membership ----------------------

    private void confirmMembershipPurchase(String chatId, String userId, String appId, Integer chatSettings, String planId) {
        MembershipPlan plan = getPlan(planId);
        if (plan == null) {
            sendText(chatId, userId, appId, chatSettings, "Sorry, I couldn't find that plan.");
            return;
        }

        PaymentContext ctx = new PaymentContext();
        ctx.reason = PAY_REASON_MEMBERSHIP;
        ctx.planId = plan.id;
        ctx.amountUsd = plan.priceUsd;
        ctx.currency = "USD";
        ctx.reference = generatePaymentReference();

        UserState st = getState(userId);
        st.lastPaymentContext = ctx;

        String msg = "Membership Purchase:\n\n" + planToText(plan) + "\n\n" +
                "Use the menu buttons to simulate payment: Success / Failed / Cancel.";

        sendText(chatId, userId, appId, chatSettings, msg);
    }

    // ---------------------- Support ----------------------

    private void beginSupport(String chatId, String userId, String appId, Integer chatSettings, String topic) {
        UserState st = getState(userId);
        st.mode = "SUPPORT_MESSAGE";
        st.supportTopic = topic;
        st.supportRelatedBookingNo = "";
        sendText(chatId, userId, appId, chatSettings, "Got it. Topic: " + topic + "\n\nPlease write a short message describing the issue.");
    }

    private void beginSupportFromBooking(String chatId, String userId, String appId, Integer chatSettings, String bookingNo) {
        Booking b = bookingsByBookingNo.get(bookingNo);
        if (b == null || !userId.equals(b.userId)) {
            sendText(chatId, userId, appId, chatSettings, "Sorry, I couldn't find that booking.");
            return;
        }
        UserState st = getState(userId);
        st.mode = "SUPPORT_MESSAGE";
        st.supportTopic = "Booking Problem";
        st.supportRelatedBookingNo = bookingNo;
        sendText(chatId, userId, appId, chatSettings, "Sure. Please write a short message for support.\n\n(Booking: " + bookingNo + ")");
    }

    private void handleSupportMessage(String chatId, String userId, String appId, Integer chatSettings, String message) {
        if (message.length() < 5) {
            sendText(chatId, userId, appId, chatSettings, "Please write a bit more detail (at least 5 characters).");
            return;
        }

        UserState st = getState(userId);

        SupportTicket t = new SupportTicket();
        t.ticketNo = generateTicketNo();
        t.userId = userId;
        t.topic = st.supportTopic == null ? "Other" : st.supportTopic;
        t.message = message;
        t.relatedBookingNo = st.supportRelatedBookingNo;
        t.createdAtMs = System.currentTimeMillis();

        try {
            ticketsByTicketNo.put(t.ticketNo, t);
        } catch (Exception e) {
            sendText(chatId, userId, appId, chatSettings, "Support request could not be submitted. Please try again.");
            return;
        }

        st.mode = "";
        st.supportTopic = "";
        st.supportRelatedBookingNo = "";

        String msg = "Support request received ✅\n\n" +
                "Ticket number: " + t.ticketNo + "\n" +
                "Topic: " + t.topic + "\n\n" +
                "Our team will get back to you as soon as possible.";

        sendText(chatId, userId, appId, chatSettings, msg);
    }

    // ---------------------- Back handling ----------------------

    private void handleBack(String chatId, String userId, String appId, Integer chatSettings) {
        UserState st = getState(userId);
        if (st.mode != null && st.mode.length() > 0) {
            st.mode = "";
            st.pendingWorkshopId = "";
            st.supportTopic = "";
            st.supportRelatedBookingNo = "";
            sendMainMenu(chatId, userId, appId, chatSettings);
            return;
        }
        sendMainMenu(chatId, userId, appId, chatSettings);
    }

    private void resetState(String userId) {
        UserState st = getState(userId);
        st.mode = "";
        st.pendingWorkshopId = "";
        st.supportTopic = "";
        st.supportRelatedBookingNo = "";
        st.lastPaymentContext = null;
    }

    private UserState getState(String userId) {
        UserState st = stateByUserId.get(userId);
        if (st == null) {
            st = new UserState();
            st.mode = "";
            st.pendingWorkshopId = "";
            st.supportTopic = "";
            st.supportRelatedBookingNo = "";
            stateByUserId.put(userId, st);
        }
        return st;
    }

    // ---------------------- Workshop inventory ----------------------

    private void initWorkshops() {
        addWorkshop(new Workshop("WS_MOBILE_APP", CATEGORY_SOFTWARE,
                "Build Your First Mobile App",
                "A hands-on workshop to build a simple mobile app from scratch and understand core mobile concepts.",
                "2026-07-10", "18:00", "3 hours", "Nour Al-Khateeb", "Onsite - SkillHub Downtown", new BigDecimal("89"), 18));
        addWorkshop(new Workshop("WS_JAVA_BACKEND", CATEGORY_SOFTWARE,
                "Backend Development with Java",
                "Build REST APIs using Java fundamentals, clean architecture, and practical backend patterns.",
                "2026-07-15", "17:30", "4 hours", "Omar Hussein", "Online (Live)", new BigDecimal("129"), 22));
        addWorkshop(new Workshop("WS_ANGULAR", CATEGORY_SOFTWARE,
                "Modern Angular Development",
                "Develop modern web apps with Angular, components, routing, and best practices.",
                "2026-07-20", "18:30", "3.5 hours", "Sara Ibrahim", "Onsite - SkillHub Downtown", new BigDecimal("119"), 16));

        addWorkshop(new Workshop("WS_SQL", CATEGORY_DATA,
                "SQL for Data Analysis",
                "Learn SQL queries, joins, aggregations, and how to turn raw data into insights.",
                "2026-07-12", "19:00", "3 hours", "Maya Adel", "Online (Live)", new BigDecimal("79"), 30));
        addWorkshop(new Workshop("WS_POWERBI", CATEGORY_DATA,
                "Power BI Fundamentals",
                "Create dashboards, build a data model, and learn the basics of DAX for reporting.",
                "2026-07-18", "18:00", "3 hours", "Karim Said", "Onsite - SkillHub Downtown", new BigDecimal("99"), 20));

        addWorkshop(new Workshop("WS_GENAI", CATEGORY_AI,
                "Introduction to Generative AI",
                "Understand what generative AI is, common use cases, and how to use it responsibly.",
                "2026-07-14", "18:00", "2.5 hours", "Dr. Lina Farouk", "Online (Live)", new BigDecimal("109"), 40));
        addWorkshop(new Workshop("WS_AUTOMATION", CATEGORY_AI,
                "Building AI Automation Workflows",
                "Design practical AI-driven workflows for content, support, and operations.",
                "2026-07-22", "18:30", "3 hours", "Yousef Hamdi", "Online (Live)", new BigDecimal("139"), 25));
        addWorkshop(new Workshop("WS_PROMPT", CATEGORY_AI,
                "Prompt Engineering Fundamentals",
                "Learn prompting patterns and techniques to get better outputs from AI assistants.",
                "2026-07-25", "17:00", "2.5 hours", "Hana Mostafa", "Onsite - SkillHub Downtown", new BigDecimal("89"), 28));

        addWorkshop(new Workshop("WS_GROWTH", CATEGORY_BUSINESS,
                "Marketing Foundations for Growth",
                "Build a practical marketing plan, define personas, channels, and measure outcomes.",
                "2026-07-16", "18:00", "3 hours", "Rami Khalil", "Onsite - SkillHub Downtown", new BigDecimal("89"), 24));
    }

    private void addWorkshop(Workshop w) {
        workshopsById.put(w.id, w);
    }

    private List<Workshop> listWorkshopsByCategory(String category) {
        List<Workshop> list = new ArrayList<Workshop>();
        for (Map.Entry<String, Workshop> e : workshopsById.entrySet()) {
            Workshop w = e.getValue();
            if (w != null && category != null && category.equals(w.category)) {
                list.add(w);
            }
        }
        for (int i = 0; i < list.size(); i++) {
            for (int j = i + 1; j < list.size(); j++) {
                Workshop a = list.get(i);
                Workshop b = list.get(j);
                if (compare(a.date, b.date) > 0) {
                    list.set(i, b);
                    list.set(j, a);
                } else if (compare(a.date, b.date) == 0 && compare(a.name, b.name) > 0) {
                    list.set(i, b);
                    list.set(j, a);
                }
            }
        }
        return list;
    }

    private String formatWorkshopDetails(Workshop w) {
        int available = getAvailableSeats(w.id);
        return "Workshop Details:\n\n" +
                "Name: " + w.name + "\n" +
                "Description: " + w.description + "\n" +
                "Date: " + w.date + "\n" +
                "Time: " + w.time + "\n" +
                "Duration: " + w.duration + "\n" +
                "Instructor: " + w.instructor + "\n" +
                "Location: " + w.location + "\n" +
                "Price: " + money(w.priceUsd) + " USD\n" +
                "Available seats: " + available;
    }

    private int getAvailableSeats(String workshopId) {
        Workshop w = workshopsById.get(workshopId);
        if (w == null) {
            return 0;
        }
        int confirmed = countConfirmedBookingsForWorkshop(workshopId);
        int remaining = w.totalSeats - confirmed;
        return remaining < 0 ? 0 : remaining;
    }

    private int countConfirmedBookingsForWorkshop(String workshopId) {
        int c = 0;
        for (Map.Entry<String, Booking> e : bookingsByBookingNo.entrySet()) {
            Booking b = e.getValue();
            if (b != null && workshopId.equals(b.workshopId) && STATUS_CONFIRMED.equals(b.status)) {
                c++;
            }
        }
        return c;
    }

    // ---------------------- Helpers ----------------------

    private void sendText(String chatId, String userId, String appId, Integer chatSettings, String text) {
        api.sendText(chatId, text, Utils.getUniqueId(), null, userId, new Integer(0), Boolean.FALSE, chatSettings, null, null, null, appId);
    }

    private boolean equalsAny(String value, String[] options) {
        if (value == null || options == null) {
            return false;
        }
        for (int i = 0; i < options.length; i++) {
            String o = options[i];
            if (o != null && o.equalsIgnoreCase(value)) {
                return true;
            }
        }
        return false;
    }

    private boolean startsWith(String s, String p) {
        return s != null && p != null && s.startsWith(p);
    }

    private String cleanMobile(String m) {
        if (m == null) {
            return "";
        }
        String t = m.trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch >= '0' && ch <= '9') {
                sb.append(ch);
            } else if (ch == '+' && sb.length() == 0) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private boolean looksLikeEmail(String email) {
        if (email == null) {
            return false;
        }
        String t = email.trim();
        int at = t.indexOf('@');
        int dot = t.lastIndexOf('.');
        return at > 0 && dot > at + 1 && dot < t.length() - 1;
    }

    private String safeFirstName(String fullName) {
        if (fullName == null) {
            return "there";
        }
        String t = fullName.trim();
        int sp = t.indexOf(' ');
        if (sp > 0) {
            return t.substring(0, sp);
        }
        return t;
    }

    private String generateBookingNo() {
        return "BK-" + UUID.randomUUID().toString().toUpperCase().replace('-', 'X').substring(0, 10);
    }

    private String generateTicketNo() {
        return "TKT-" + UUID.randomUUID().toString().toUpperCase().replace('-', 'Z').substring(0, 10);
    }

    private String generatePaymentReference() {
        return "PAY-" + UUID.randomUUID().toString().toUpperCase().replace('-', 'Y').substring(0, 12);
    }

    private Booking findExistingBooking(String userId, String workshopId) {
        List<Booking> list = getBookingsForUser(userId);
        for (int i = 0; i < list.size(); i++) {
            Booking b = list.get(i);
            if (b != null && workshopId.equals(b.workshopId) && !STATUS_CANCELLED.equals(b.status)) {
                return b;
            }
        }
        return null;
    }

    private List<Booking> getBookingsForUser(String userId) {
        List<Booking> res = new ArrayList<Booking>();
        List<String> ids = bookingNosByUserId.get(userId);
        if (ids == null) {
            return res;
        }
        for (int i = 0; i < ids.size(); i++) {
            Booking b = bookingsByBookingNo.get(ids.get(i));
            if (b != null) {
                res.add(b);
            }
        }
        for (int i = 0; i < res.size(); i++) {
            for (int j = i + 1; j < res.size(); j++) {
                Booking a = res.get(i);
                Booking b = res.get(j);
                if (a.createdAtMs < b.createdAtMs) {
                    res.set(i, b);
                    res.set(j, a);
                }
            }
        }
        return res;
    }

    private void appendBookingsGroup(StringBuilder sb, List<Booking> list, String status, String title) {
        sb.append(title).append(":\n");
        int count = 0;
        for (int i = 0; i < list.size(); i++) {
            Booking b = list.get(i);
            if (b != null && status.equals(b.status)) {
                sb.append("- ").append(b.bookingNo).append(" | ").append(b.workshopName).append(" | ").append(b.date).append(" ").append(b.time);
                if (STATUS_PENDING_PAYMENT.equals(b.status)) {
                    sb.append(" | Due: ").append(money(b.amountUsd)).append(" USD");
                }
                sb.append("\n");
                count++;
            }
        }
        if (count == 0) {
            sb.append("(none)\n");
        }
        sb.append("\n");
    }

    private String money(BigDecimal v) {
        return v == null ? "0" : v.toPlainString();
    }

    private int compare(String a, String b) {
        if (a == null && b == null) {
            return 0;
        }
        if (a == null) {
            return -1;
        }
        if (b == null) {
            return 1;
        }
        return a.compareTo(b);
    }

    private boolean isCancellationAllowed(Booking b) {
        if (b == null) {
            return false;
        }
        if (STATUS_PENDING_PAYMENT.equals(b.status)) {
            return true;
        }
        long now = System.currentTimeMillis();
        long tenMin = 10L * 60L * 1000L;
        if (b.paidAtMs > 0 && (now - b.paidAtMs) <= tenMin) {
            return true;
        }
        return false;
    }

    private MembershipPlan getPlan(String planId) {
        if ("MONTHLY".equals(planId)) {
            MembershipPlan p = new MembershipPlan();
            p.id = "MONTHLY";
            p.name = "Monthly Learning Pass";
            p.priceUsd = new BigDecimal("29");
            p.validity = "Valid for one month";
            p.features = new String[] { "Access to selected online workshops" };
            return p;
        }
        if ("ANNUAL".equals(planId)) {
            MembershipPlan p = new MembershipPlan();
            p.id = "ANNUAL";
            p.name = "Annual Learning Pass";
            p.priceUsd = new BigDecimal("249");
            p.validity = "Valid for twelve months";
            p.features = new String[] { "Access to selected online workshops", "Priority booking" };
            return p;
        }
        return null;
    }

    private String planToText(MembershipPlan p) {
        StringBuilder sb = new StringBuilder();
        sb.append(p.name).append("\n\n");
        for (int i = 0; i < p.features.length; i++) {
            sb.append("- ").append(p.features[i]).append("\n");
        }
        sb.append("- ").append(p.validity).append("\n");
        sb.append("\nPrice: ").append(money(p.priceUsd)).append(" USD");
        return sb.toString();
    }

    private PaymentContext decodePay(String s) {
        if (s == null) {
            return null;
        }
        String t = s.replace('_', ' ');
        String[] parts = split(t, '|', 5);
        if (parts == null || parts.length < 5) {
            return null;
        }
        PaymentContext ctx = new PaymentContext();
        ctx.reason = parts[0];
        ctx.bookingNo = parts[1];
        ctx.planId = parts[2];
        try {
            if (parts[3] != null && parts[3].length() > 0) {
                ctx.amountUsd = new BigDecimal(parts[3]);
            }
        } catch (Exception e) {
            ctx.amountUsd = null;
        }
        ctx.reference = parts[4];
        ctx.currency = "USD";
        return ctx;
    }

    private String[] split(String s, char delim, int maxParts) {
        if (s == null) {
            return null;
        }
        List<String> parts = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == delim && (maxParts <= 0 || parts.size() < (maxParts - 1))) {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        parts.add(cur.toString());
        String[] arr = new String[parts.size()];
        for (int i = 0; i < parts.size(); i++) {
            arr[i] = parts.get(i);
        }
        return arr;
    }

    // ---------------------- Data classes ----------------------

    private static class CustomerProfile {
        String fullName = "";
        String mobile = "";
        String email = "";

        boolean isComplete() {
            return fullName != null && fullName.trim().length() > 0 &&
                    mobile != null && mobile.trim().length() > 0 &&
                    email != null && email.trim().length() > 0;
        }
    }

    private static class Workshop {
        String id;
        String category;
        String name;
        String description;
        String date;
        String time;
        String duration;
        String instructor;
        String location;
        BigDecimal priceUsd;
        int totalSeats;

        Workshop(String id, String category, String name, String description, String date, String time,
                 String duration, String instructor, String location, BigDecimal priceUsd, int totalSeats) {
            this.id = id;
            this.category = category;
            this.name = name;
            this.description = description;
            this.date = date;
            this.time = time;
            this.duration = duration;
            this.instructor = instructor;
            this.location = location;
            this.priceUsd = priceUsd;
            this.totalSeats = totalSeats;
        }
    }

    private static class Booking {
        String bookingNo;
        String userId;
        String workshopId;
        String workshopName;
        String date;
        String time;
        String location;
        BigDecimal amountUsd;

        String status;

        String paymentReference;
        BigDecimal paidAmountUsd;

        long createdAtMs;
        long paidAtMs;
        long cancelledAtMs;
    }

    private static class MembershipPlan {
        String id;
        String name;
        String[] features;
        String validity;
        BigDecimal priceUsd;
    }

    private static class Membership {
        String userId;
        String planId;
        String planName;
        boolean active;
        String paymentReference;
        BigDecimal paidAmountUsd;
        String currency;
        long activatedAtMs;
    }

    private static class SupportTicket {
        String ticketNo;
        String userId;
        String topic;
        String message;
        String relatedBookingNo;
        long createdAtMs;
    }

    private static class PaymentContext {
        String reason;
        String bookingNo;
        String planId;
        BigDecimal amountUsd;
        String currency;
        String reference;
    }

    private static class UserState {
        String mode;
        String pendingWorkshopId;
        String supportTopic;
        String supportRelatedBookingNo;
        PaymentContext lastPaymentContext;
    }
}
