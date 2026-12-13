package ru.selfin.backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import ru.selfin.backend.dto.FundPlannerDto;
import ru.selfin.backend.dto.FundsOverviewDto;
import ru.selfin.backend.dto.TargetFundCreateDto;
import ru.selfin.backend.dto.TargetFundDto;
import ru.selfin.backend.service.FundPlannerService;
import ru.selfin.backend.service.GoalContributionService;
import ru.selfin.backend.service.SandboxLayout;
import ru.selfin.backend.service.TargetFundService;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * REST-контроллер целевых фондов (копилок) и кармашка.
 * Операция пополнения фонда идемпотентна через заголовок {@code Idempotency-Key}.
 *
 * @see ru.selfin.backend.service.TargetFundService
 */
@Tag(name = "Целевые фонды", description = "Управление фондами накоплений и кармашком")
@Validated
@RestController
@RequestMapping("/api/v1/funds")
@RequiredArgsConstructor
public class TargetFundController {

    private final TargetFundService fundService;
    private final FundPlannerService fundPlannerService;
    private final GoalContributionService contributions;

    @Operation(summary = "Обзор всех фондов", description = "Возвращает баланс кармашка и список всех активных целевых фондов с прогрессом")
    @GetMapping
    public FundsOverviewDto getOverview() {
        return fundService.getOverview();
    }

    @Operation(summary = "Планировщик фондов", description = "Возвращает агрегаты по 36 месяцам начиная с текущего: доходы, обязательные расходы, все расходы")
    @GetMapping("/planner")
    public FundPlannerDto getPlanner() {
        return fundPlannerService.getPlanner();
    }

    @Operation(summary = "Создать новый целевой фонд")
    @WritesData
    @PostMapping
    public TargetFundDto create(@Valid @RequestBody TargetFundCreateDto dto) {
        return fundService.create(dto);
    }

    @Operation(summary = "Обновить целевой фонд", description = "Изменяет название, целевую сумму, срок достижения и приоритет фонда")
    @WritesData
    @PutMapping("/{id}")
    public TargetFundDto update(
            @Parameter(description = "ID фонда") @PathVariable UUID id,
            @Valid @RequestBody TargetFundCreateDto dto) {
        return fundService.update(id, dto);
    }

    @Operation(summary = "Поставить взносы цели (срез 6, п. 2)",
            description = "Плановый перевод в цель с повтором до срока по нынешнему остатку: сумма — остаток на число "
                    + "взносов, день — день основного дохода. Стоявшие вперёд заменяются. Без срока или суммы — 400.")
    @WritesData
    @PostMapping("/{id}/contributions")
    public SandboxLayout.GoalContributions scheduleContributions(@Parameter(description = "ID цели") @PathVariable UUID id) {
        return contributions.schedule(fundService.goal(id));
    }

    @Operation(summary = "Строка взносов для листа цели (срез 6, п. 1)",
            description = "«По N в месяц, D-го, K взносов до …» — те же числа, что запишут взносы. Новая цель — сумма, "
                    + "срок и счёт, где будут лежать; существующая — fundId: накопленное и внесённые взносы — её.")
    @GetMapping("/contributions/preview")
    public SandboxLayout.GoalContributions previewContributions(
            @RequestParam @NotNull BigDecimal amount,
            @RequestParam @NotNull java.time.LocalDate targetDate,
            @RequestParam(required = false) UUID accountId,
            @RequestParam(required = false) UUID fundId) {
        return contributions.preview(amount, targetDate, accountId, fundId != null ? fundService.goal(fundId) : null);
    }

    @Operation(summary = "Удалить целевой фонд",
            description = "Soft delete. Если на копилке лежат деньги, обязателен параметр money: "
                    + "RETURN — вернуть их в свободные деньги, SPENT — признать потраченными "
                    + "на цель. Без него 409: молча решать судьбу денег продукт не вправе.")
    @WritesData
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @Parameter(description = "ID фонда") @PathVariable UUID id,
            @Parameter(description = "Судьба денег: RETURN | SPENT")
            @RequestParam(required = false) ru.selfin.backend.model.enums.FundMoneyDisposal money) {
        fundService.delete(id, money);
    }

    @Operation(summary = "Перевести средства в фонд", description = "Добавляет указанную сумму на баланс фонда (пополнение из кармашка). "
            +
            "Требует Idempotency-Key для защиты от двойного зачисления.")
    @WritesData
    @PostMapping("/{id}/transfer")
    public TargetFundDto transfer(
            @Parameter(description = "ID фонда") @PathVariable UUID id,
            @Parameter(description = "UUID для идемпотентности", required = true) @RequestHeader("Idempotency-Key") UUID idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        return fundService.transferToPocket(id, idempotencyKey, request.amount(),
                request.confirmed(), request.scope(), request.date(), request.description());
    }

    @Operation(summary = "Записать параметры примерки копилки/кредита: цель, срок, ставку и срок кредита (ANO-162)",
            description = "Только их: счёт, имя, вид и приоритет не трогает — отсутствующий счёт здесь не "
                    + "«отвязать», как в PUT. Не присланное не меняется, кроме цели. Не хотелка — 404.")
    @WritesData
    @PatchMapping("/{id}/wishlist-params")
    public void applyWishlistParams(
            @Parameter(description = "ID фонда") @PathVariable UUID id,
            @Valid @RequestBody ru.selfin.backend.dto.wishlist.FundWishlistParamsDto dto) {
        fundService.applyWishlistParams(id, dto);
    }

    @Operation(summary = "Сменить wishlist-статус копилки/кредита (OPEN/FIXED/DISMISSED)")
    @WritesData
    @PatchMapping("/{id}/wishlist-status")
    public void setWishlistStatus(
            @Parameter(description = "ID фонда") @PathVariable UUID id,
            @RequestBody ru.selfin.backend.dto.wishlist.WishlistStatusUpdateDto dto) {
        fundService.setWishlistStatus(id,
                ru.selfin.backend.model.enums.WishlistStatus.valueOf(dto.status()),
                dto.deleteArtifactRequested());
    }

    /**
     * Тело запроса на перемещение денег между счётом и копилкой.
     *
     * <p>Сумма ЗНАКОВАЯ (ANO-87, спека §4.1): положительная — отложить, отрицательная —
     * забрать обратно. Отдельной ручки для обратного перевода нет осознанно: это одно
     * действие «переместить», направление задаёт знак.
     *
     * @param amount  сумма перемещения, не ноль
     * @param confirm человек увидел предупреждение «переводите больше, чем есть» и настаивает.
     *        {@code null} трактуется как «не подтверждено» (спека §4.2).
     * @param scope   горизонт, выбранный на карточке кармашка (ANO-88): вопрос задаётся по тому
     *        же числу, что человек видит. {@code null} — «до дохода», как по умолчанию.
     * @param date        день перевода (ANO-169): быстрый ввод записывает перевод, который человек
     *                    уже сделал, — возможно, вчера. {@code null} — сегодня, как у кнопки «Пополнить».
     *                    Будущий день — 400: перевода, которого ещё не было, нет и в копилке.
     * @param description необязательный комментарий к переводу; пустой или {@code null} — прежняя
     *                    заглушка {@code "В копилку: <имя копилки>"}
     */
    record TransferRequest(@NotNull BigDecimal amount, Boolean confirm, String scope,
                           java.time.LocalDate date, String description) {

        TransferRequest(BigDecimal amount, Boolean confirm, String scope, java.time.LocalDate date) {
            this(amount, confirm, scope, date, null);
        }

        boolean confirmed() {
            return Boolean.TRUE.equals(confirm);
        }
    }
}
