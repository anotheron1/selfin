package ru.selfin.backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.dto.wishlist.ConvertWishlistResponseDto;
import ru.selfin.backend.dto.wishlist.SandboxFixRequestDto;
import ru.selfin.backend.dto.wishlist.SandboxFixRequestDto.Method;
import ru.selfin.backend.dto.wishlist.WishlistItemDto;
import ru.selfin.backend.exception.ResourceNotFoundException;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.TargetFund;
import ru.selfin.backend.model.enums.FundPurchaseType;
import ru.selfin.backend.model.enums.FundStatus;
import ru.selfin.backend.model.enums.WishlistStatus;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.TargetFundRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;

/**
 * «Решить» хотелку (срез 6): одна запись {@code POST /wishlist/items/{id}/fix} — «разом», «копить» или «частями».
 * Хотелка-событие при «копить»/«частями» получает копилку и ссылку {@code convertedToFundId} на неё; копилка и
 * кредит решаются на месте, график кредита — бронью на ту же копилку ({@link CreditPaymentService}).
 *
 * <p>Прежняя ручка {@code /convert} снята: фронт её не зовёт с «Примерить покупку». Заведённые ею строки — план из
 * хотелки ({@code convertedToEventId}) и копилки-копии — остались в данных; их хотелку снова решить нельзя: 409. Не найден → 404.
 *
 * <p>Вся логика в одном {@link Transactional}-методе: при любой ошибке откатывается
 * целиком (all-or-nothing) — источник не остаётся помеченным FIXED без артефакта.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class WishlistConversionService {

    private final FinancialEventRepository eventRepository;
    private final TargetFundRepository fundRepository;
    private final CreditPaymentService creditPayments;
    private final GoalContributionService contributions;
    private final AccountBalanceService accountBalanceService;
    /** ANO-39: «сегодня» приходит извне — иначе календарную логику не проверить детерминированно. */
    private final Clock clock;

    /** Потолок растяжки при фиксации — как горизонт симуляции хотелок (60 мес). */
    private static final int MAX_STRETCH_MONTHS = 60;

    // ====== ANO-34 §1: фиксация переносит параметры примерки ======

    /**
     * Применяет подкрученные в примерке параметры к источнику и переводит его в FIXED —
     * одной транзакцией (ANO-34 §1).
     *
     * <p>Раньше «Зафиксировать» меняло только статус, и сумма/дата/растяжка оставались
     * в клиентском черновике: примерка показывала одно, план получал другое. Логика живёт
     * на сервере, потому что два правила клиенту знать неоткуда: amount у фонда — это ОСТАТОК,
     * а не цель, а запись через PUT /events без характера подставила бы характер категории —
     * у «Хотелок» это MEDIUM, — и не прошла бы: характер хотелки всегда LOW (ANO-183; раньше
     * отказывала база, chk_wishlist_status_only_low).
     *
     * @throws ResourceNotFoundException 404, если источник не найден
     * @throws ResponseStatusException   409, если источник уже сконвертирован; 400 на параметрах
     */
    @Transactional
    public ConvertWishlistResponseDto applyAndFix(UUID itemId, SandboxFixRequestDto req) {
        return applyAndFix(itemId, req, LocalDate.now(clock));
    }

    /** Тестовый вход с явным «сегодня»: раскладка взносов календарно-зависима. */
    @Transactional
    ConvertWishlistResponseDto applyAndFix(UUID itemId, SandboxFixRequestDto req, LocalDate today) {
        // Растяжка задаёт срок только у «копить»; «разом» и «частями» берут дату покупки из поля даты.
        int stretch = req.method() == Method.ONCE || req.method() == Method.PARTS ? 0 : req.stretchOrZero();
        if (stretch > MAX_STRETCH_MONTHS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "stretchMonths must not exceed " + MAX_STRETCH_MONTHS + ": " + stretch);
        }
        // Срез 6, п. 4: «частями» без ставки и срока графика не поставит — отказ до любой записи.
        if (req.method() == Method.PARTS && (req.creditRate() == null || req.creditTermMonths() == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "для «частями» нужны ставка и срок");
        }
        return switch (req.sourceKind()) {
            case "WISHLIST" -> fixWishlistEvent(itemId, req, stretch, today);
            case "SAVINGS", "CREDIT" -> fixFund(itemId, req, stretch, today);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Unsupported sourceKind: " + req.sourceKind());
        };
    }

    private ConvertWishlistResponseDto fixWishlistEvent(UUID itemId, SandboxFixRequestDto req,
                                                        int stretch, LocalDate today) {
        FinancialEvent src = eventRepository.findById(itemId)
                .filter(e -> !e.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("FinancialEvent", itemId));
        ensureNotConverted(src.getConvertedToEventId(), src.getConvertedToFundId());

        // Параметры пишем ДО ветвления: и «остаётся хотелкой», и «растянуть в копилку»
        // должны увидеть ровно то, что было на экране. priority/категорию/url не трогаем —
        // событие обязано остаться LOW-хотелкой, иначе выпадет из wishlist-выборок.
        src.setPlannedAmount(req.amount());
        src.setDate(requireFutureDate(req.date(), today));
        src.setWishlistStatus(WishlistStatus.FIXED);

        Method method = req.method();
        if (method == Method.ONCE || method == null && stretch < 1) {
            eventRepository.save(src);
            return new ConvertWishlistResponseDto(itemId, "FIXED", null, "EVENT_PARAMS", null);
        }

        // Растянутая хотелка → копилка с подкрученной суммой (раньше бралась исходная).
        // Срез 6, п. 4: «копить» — цель с взносами планом; «частями» — копилка-кредит с графиком бронью, как у
        // кредита из примерки. Хотелка ссылается на созданное: «Вернуть в обсуждение» с удалением снимет его с серией.
        TargetFund fund = buildSavingsFund(src.getDescription(), req.amount(),
                stretch >= 1 ? SandboxLayout.stretchTargetDate(today, stretch) : src.getDate());
        if (method == Method.PARTS) {
            fund.setPurchaseType(FundPurchaseType.CREDIT);
            fund.setCreditRate(req.creditRate());
            fund.setCreditTermMonths(req.creditTermMonths());
        }
        TargetFund saved = fundRepository.save(fund);
        src.setConvertedToFundId(saved.getId());
        eventRepository.save(src);
        UUID ruleId = method == Method.PARTS ? creditPayments.schedule(saved) : null;
        if (method == Method.SAVE) contributions.schedule(saved);
        return new ConvertWishlistResponseDto(itemId, "FIXED",
                new WishlistItemDto.ConvertedToDto("FUND", saved.getId()),
                method == Method.PARTS ? "FUND_WITH_CREDIT" : "FUND", ruleId);
    }

    private ConvertWishlistResponseDto fixFund(UUID itemId, SandboxFixRequestDto req,
                                               int stretch, LocalDate today) {
        TargetFund src = fundRepository.findById(itemId)
                .filter(f -> !f.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("TargetFund", itemId));
        ensureNotConverted(src.getConvertedToEventId(), src.getConvertedToFundId());

        // Ловушка: в примерке amount копилки — ОСТАТОК (targetAmount − накопленное,
        // PocketSandboxService.buildItems), а в фонде targetAmount — полная цель.
        // Решение Кирилла 2026-07-31: «докопить ещё столько» — накопленное сохраняется.
        //
        // «Накопленное» обязано считаться ТЕМ ЖЕ правилом, что и в примерке
        // (AccountBalanceService.fundBalanceAt, ANO-9 §3.3), а не сырым currentBalance:
        // у копилки на счёте собственное поле навсегда нулевое (перевод в неё запрещён),
        // и цель усыхала бы на остаток счёта при каждой фиксации — 1 000 000 → 700 000 →
        // 400 000. Найдено ревью чанка 3.
        // Срез 6 (ревью PR 2): у «частями» сумма копилки-кредита — сумма кредита, график считается от неё. Это остаток,
        // что на экране: накопленное — первый взнос, оно остаётся в копилке, а платёж не растёт на него.
        BigDecimal balance = accountBalanceService.fundBalanceAt(src, today);
        src.setTargetAmount(req.method() == Method.PARTS ? req.amount() : req.amount().add(balance));

        // Решение Кирилла 2026-07-31: у копилки ползунок главнее поля даты. Резерв §6 всегда
        // размазывает остаток ровно до targetDate, поэтому «растянуть на меньше» иначе
        // непредставимо — дата обязана выводиться из ползунка.
        src.setTargetDate(stretch >= 1
                ? SandboxLayout.stretchTargetDate(today, stretch)
                : requireFutureDate(req.date(), today));

        if (req.creditRate() != null) src.setCreditRate(req.creditRate());
        if (req.creditTermMonths() != null) src.setCreditTermMonths(req.creditTermMonths());

        // Срез 6, п. 4: способ задаёт вид. Без способа — тип фонда, как до среза. График кредита снимается ДО смены
        // вида: правило ищется у копилок-кредитов (ревью Codex на #213).
        Method method = req.method();
        if (method == Method.PARTS) {
            src.setPurchaseType(FundPurchaseType.CREDIT);
        } else if (method != null && src.getPurchaseType() == FundPurchaseType.CREDIT) {
            creditPayments.unschedule(src.getId());
            src.setPurchaseType(FundPurchaseType.SAVINGS);
        }

        // Р2-Б (ANO-40): зафиксированный кредит — платежи бронью в плане, на этой же копилке, как
        // пункт «Кредит» диалога «Что с капиталом». Раньше фиксация меняла только статус: в плане
        // не появлялось ничего. Ставка и срок проверяются до записи — без них отказ, а не FIXED без графика.
        boolean credit = src.getPurchaseType() == FundPurchaseType.CREDIT;
        if (credit) CreditPaymentService.requireCreditParams(src);
        src.setWishlistStatus(WishlistStatus.FIXED);
        fundRepository.save(src);
        UUID ruleId = credit ? creditPayments.schedule(src) : null;
        // Срез 6 (ревью #270): у решённой цели со взносами шаг 2а своих не держит — новые сумма и срок пересчитывают взносы.
        // «Копить» ставит взносы, «разом» снимает. Цель на основной карте переводов не принимает — её держит шаг 2а.
        if (method == Method.SAVE && contributions.canSchedule(src)) contributions.schedule(src);
        else if (method == Method.ONCE) contributions.unschedule(src.getId());
        else contributions.refresh(src);
        return new ConvertWishlistResponseDto(itemId, "FIXED", null, "FUND_PARAMS", ruleId);
    }

    /**
     * Дата фиксации обязана быть строго в будущем: {@code PocketInputAssembler} резервирует
     * только события с {@code date > asOfDate}, поэтому фиксация «вчерашним» числом дала бы
     * тот же невидимый финал, ради которого задача и заведена.
     */
    private static LocalDate requireFutureDate(LocalDate date, LocalDate today) {
        if (date == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "date is required: a decision is written from tomorrow");
        }
        if (!date.isAfter(today)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "date must be in the future: " + date);
        }
        return date;
    }

    // ====== Builders ======

    private TargetFund buildSavingsFund(String name, BigDecimal amount, java.time.LocalDate targetDate) {
        return TargetFund.builder()
                .name(name)
                .status(FundStatus.FUNDING)
                .purchaseType(FundPurchaseType.SAVINGS)
                .wishlistStatus(WishlistStatus.FIXED)
                .targetAmount(amount)
                .targetDate(targetDate)
                .build();
    }

    // ====== Helpers ======

    private void ensureNotConverted(UUID convertedToEventId, UUID convertedToFundId) {
        if (convertedToEventId != null || convertedToFundId != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "already converted");
        }
    }
}
