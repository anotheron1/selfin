import { useEffect, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { fetchAnalyticsReport } from '../api';
import CategoryProgressSection from '../components/analytics/CategoryProgressSection';
import type { AnalyticsReport } from '../types/api';
import { differenceSign } from '../lib/planFact';
import { todayIso } from '../lib/factDate';
import { monthLabel, monthParam } from '../lib/months';
import BudgetStructureSection from '../components/BudgetStructureSection';
import { ScrollArea } from '../components/ui/scroll-area';

const fmt = (n: number) =>
    new Intl.NumberFormat('ru-RU', { style: 'currency', currency: 'RUB', minimumFractionDigits: 0 }).format(n);

/**
 * «Итоги месяца» — один месяц (решение 68): периоды и таблица за несколько месяцев — на «По месяцам». Месяц — из адреса
 * (`?month=2026-10`, нажатие на месяц там), иначе текущий (срез 5, п. 17). Экран целиком переписывает PR 3 среза 5.
 */
export default function Analytics() {
    const [params] = useSearchParams();
    const current = todayIso(new Date()).slice(0, 7);
    const month = monthParam(params.get('month')) ?? current;
    /** ANO-122: отчёт отклонений раскрывается действием — запрет 2 действует и здесь. */
    const [showPlanFact, setShowPlanFact] = useState(false);
    const [analytics, setAnalytics] = useState<AnalyticsReport | null>(null);
    const [loading, setLoading] = useState(true);

    useEffect(() => {
        let live = true;
        setLoading(true);
        // Месяц сменился в том же экране (вкладка, «назад») — прежние суммы не остаются под новым заголовком (ревью Gemini).
        setAnalytics(null);
        fetchAnalyticsReport(`${month}-01`)
            .then(r => { if (live) setAnalytics(r); })
            .finally(() => { if (live) setLoading(false); });
        return () => { live = false; };
    }, [month]);

    return (
        <div className="flex flex-col">
            {loading && (
                <p className="text-center py-10 text-sm text-muted-foreground animate-pulse">Загрузка...</p>
            )}

            {!loading && analytics && (
                <ScrollArea className="flex-1">
                    <div className="px-4 pt-4 pb-6 space-y-5">
                        {/* ANO-119/ANO-122: отчёт отклонений раскрывается действием, а не
                            встречает человека сам. Запрет 2 — «только по явному запросу»,
                            и «Аналитика» тут не исключение: она открывалась именно им. */}
                        <div className="rounded-2xl overflow-hidden"
                            style={{ background: 'var(--color-surface)', border: '1px solid var(--color-border)' }}>
                            <button onClick={() => setShowPlanFact(v => !v)}
                                className="w-full flex items-center justify-between px-4 py-3 text-sm font-medium">
                                <span>Как прошёл {monthLabel(month)}</span>
                                <span style={{ color: 'var(--color-text-muted)' }}>
                                    {showPlanFact ? 'свернуть' : 'посмотреть'}
                                </span>
                            </button>
                        </div>
                        {showPlanFact && <PlanFactSection planFact={analytics.planFact} />}
                        {/* Полосы и прогноз считаются по текущему месяцу (дашборд): у другого месяца они были бы чужими. */}
                        {showPlanFact && month === current && <CategoryProgressSection />}
                        {/* «Структура месяца» — тот же разбор прошлого, поэтому живёт под тем же
                            раскрытием (ANO-122). С ANO-165 — только числа, без оценок. */}
                        {showPlanFact && analytics.priorityBreakdown && (
                            <BudgetStructureSection breakdown={analytics.priorityBreakdown} />
                        )}
                    </div>
                </ScrollArea>
            )}

            {!loading && analytics && analytics.planFact.categories.length === 0 && (
                <p className="text-center py-10 text-sm" style={{ color: 'var(--color-text-muted)' }}>
                    Нет данных за {month === current ? 'текущий месяц' : monthLabel(month)}.
                </p>
            )}
        </div>
    );
}

// ─── Секция: Отчёт План-Факт ─────────────────────────────────────────────────

function PlanFactSection({ planFact }: { planFact: AnalyticsReport['planFact'] }) {
    const incomeRows = planFact.categories.filter(c => c.type === 'INCOME');
    const expenseRows = planFact.categories.filter(c => c.type === 'EXPENSE');

    return (
        <div className="rounded-2xl p-5"
            style={{ background: 'var(--color-surface)', border: '1px solid var(--color-border)' }}>
            <h3 className="font-semibold text-sm mb-3" style={{ color: 'var(--color-text-muted)' }}>
                ОТЧЁТ ПЛАН-ФАКТ
            </h3>

            {incomeRows.length > 0 && (
                <PlanFactGroup label="Доходы" rows={incomeRows}
                    totalPlanned={planFact.totalPlannedIncome}
                    totalFact={planFact.totalFactIncome} />
            )}

            {expenseRows.length > 0 && (
                <PlanFactGroup label="Расходы" rows={expenseRows}
                    totalPlanned={planFact.totalPlannedExpense}
                    totalFact={planFact.totalFactExpense}
                    mt={incomeRows.length > 0} />
            )}

            {planFact.categories.length === 0 && (
                <p className="text-sm text-center py-2" style={{ color: 'var(--color-text-muted)' }}>Нет данных</p>
            )}
        </div>
    );
}

/**
 * ANO-123, правило 12: разница — факт минус план, как есть, без цвета и без «в пользу».
 * Превышенное ожидание не краснеет и не считается провалом — оно становится новым числом.
 */
function PlanFactGroup({ label, rows, totalPlanned, totalFact, mt }: {
    label: string;
    rows: AnalyticsReport['planFact']['categories'];
    totalPlanned: number;
    totalFact: number;
    mt?: boolean;
}) {
    const totalDifference = totalFact - totalPlanned;
    return (
        <div className={mt ? 'mt-4' : ''}>
            <p className="text-xs font-semibold mb-2" style={{ color: 'var(--color-text-muted)' }}>
                {label.toUpperCase()}
            </p>
            <table className="w-full text-sm table-fixed">
                <thead>
                    <tr style={{ color: 'var(--color-text-muted)', fontSize: '11px' }}>
                        <th className="text-left pb-1 font-normal w-2/5">Категория</th>
                        <th className="text-right pb-1 font-normal">План</th>
                        <th className="text-right pb-1 font-normal">Факт</th>
                        <th className="text-right pb-1 font-normal">Разница</th>
                    </tr>
                </thead>
                <tbody>
                    {rows.map(row => (
                        <tr key={row.categoryName}
                            style={{ borderTop: '1px solid var(--color-border)' }}>
                            <td className="py-1.5 max-w-0">
                                <span className="block truncate">{row.categoryName}</span>
                            </td>
                            <td className="py-1.5 text-right" style={{ color: 'var(--color-text-muted)' }}>{fmt(row.planned)}</td>
                            <td className="py-1.5 text-right">{fmt(row.fact)}</td>
                            {/* Бэк отдаёт delta = факт − план — её и показываем */}
                            <td className="py-1.5 text-right font-medium">
                                {differenceSign(row.delta)}{fmt(Math.abs(row.delta))}
                            </td>
                        </tr>
                    ))}
                    <tr style={{ borderTop: '2px solid var(--color-border)', fontWeight: 600 }}>
                        <td className="py-1.5 max-w-0">Итого</td>
                        <td className="py-1.5 text-right" style={{ color: 'var(--color-text-muted)' }}>{fmt(totalPlanned)}</td>
                        <td className="py-1.5 text-right">{fmt(totalFact)}</td>
                        <td className="py-1.5 text-right">
                            {differenceSign(totalDifference)}{fmt(Math.abs(totalDifference))}
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    );
}


