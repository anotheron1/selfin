/**
 * Интерактивные тесты потоков записи из ожиданий и «своё» брони (дефекты 2–3, ревью Codex):
 * монтируют реальные React-компоненты (`PlanFactSheet`, `Budget`, `QuickAddModal`, `UndoToast`, `WeekGrid`)
 * через `react-dom/client` (`createRoot` + `act`) с живыми `useState` / `useEffect` / `key` / таймерами.
 *
 * Проверяют:
 * 1. Бронь 1 000, частичная запись 300, «Больше не нужно» (`closePlan: true`): сервер уменьшает `plannedAmount`,
 *    поэтому `PlanFactSheet` и `Budget` не показывают `UndoToast` и не обещают вернуть бронь к 1 000 одной отменой;
 *    прежнее поведение «своё» брони сохранено.
 * 2. Два быстрых ввода из ожидания подряд (`PlanFactSheet` по явной строке и `QuickAddModal` по кружку «+»):
 *    форма открывается немедленно во время 8-секундного `UndoToast`, обе записи уходят с корректными параметрами,
 *    а «Отменить» на второй всплывашке удаляет именно вторую запись (таймер свежий, старый не закрывает новую).
 * 3. Иерархия `z-index`: `UndoToast` (`z-40`) строго ниже модальных форм `FormSheet` и `ExpectationSheet` (`z-50`).
 */
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import type { ReactElement, ReactNode } from 'react';
import { act } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Category, FinancialEvent, PocketResponse } from '../../types/api';

// ── Минимальный DOM-слой для react-dom/client в Node-среде Vitest ──────────────────────────────────────────

type Listener = (ev: unknown) => void;

class MiniNode {
    nodeType: number;
    parentNode: MiniElement | null = null;
    childNodes: MiniNode[] = [];
    ownerDocument: MiniDocument;
    constructor(nodeType: number, doc: MiniDocument) {
        this.nodeType = nodeType;
        this.ownerDocument = doc;
    }
    get firstChild() { return this.childNodes[0] ?? null; }
    get lastChild() { return this.childNodes[this.childNodes.length - 1] ?? null; }
    get nextSibling(): MiniNode | null {
        if (!this.parentNode) return null;
        const i = this.parentNode.childNodes.indexOf(this);
        return i >= 0 ? this.parentNode.childNodes[i + 1] ?? null : null;
    }
    get previousSibling(): MiniNode | null {
        if (!this.parentNode) return null;
        const i = this.parentNode.childNodes.indexOf(this);
        return i > 0 ? this.parentNode.childNodes[i - 1] ?? null : null;
    }
    get textContent(): string { return ''; }
    set textContent(_v: string) {}
}

class MiniText extends MiniNode {
    nodeValue: string;
    constructor(text: string, doc: MiniDocument) { super(3, doc); this.nodeValue = String(text); }
    get data() { return this.nodeValue; }
    set data(v: string) { this.nodeValue = String(v); }
    override get textContent() { return this.nodeValue; }
    override set textContent(v: string) { this.nodeValue = String(v); }
}

class MiniElement extends MiniNode {
    tagName: string;
    nodeName: string;
    attrs = new Map<string, string>();
    style: Record<string, string> = {};
    listeners = new Map<string, Set<Listener>>();
    dataset: Record<string, string> = {};
    value = '';
    defaultValue = '';
    checked = false;
    defaultChecked = false;
    disabled = false;
    type = '';
    name = '';
    id = '';
    classList = {
        add: (...c: string[]) => {
            const set = new Set((this.className || '').split(/\s+/).filter(Boolean));
            c.forEach(x => set.add(x));
            this.className = [...set].join(' ');
        },
        remove: (...c: string[]) => {
            const set = new Set((this.className || '').split(/\s+/).filter(Boolean));
            c.forEach(x => set.delete(x));
            this.className = [...set].join(' ');
        },
        toggle: (c: string, force?: boolean) => {
            const set = new Set((this.className || '').split(/\s+/).filter(Boolean));
            const on = force ?? !set.has(c);
            if (on) set.add(c); else set.delete(c);
            this.className = [...set].join(' ');
        },
        contains: (c: string) => (this.className || '').split(/\s+/).includes(c),
    };
    constructor(tag: string, doc: MiniDocument) {
        super(1, doc);
        this.tagName = tag.toUpperCase();
        this.nodeName = this.tagName;
    }
    get className() { return this.attrs.get('class') ?? ''; }
    set className(v: string) { this.attrs.set('class', v ?? ''); }
    override get textContent(): string {
        return this.childNodes.map(c => c.textContent).join('');
    }
    override set textContent(v: string) {
        this.childNodes.forEach(c => { c.parentNode = null; });
        this.childNodes = v ? [new MiniText(v, this.ownerDocument)] : [];
        if (this.childNodes[0]) this.childNodes[0].parentNode = this;
    }
    appendChild<T extends MiniNode>(child: T): T {
        if (child.parentNode) child.parentNode.removeChild(child);
        child.parentNode = this;
        this.childNodes.push(child);
        return child;
    }
    insertBefore<T extends MiniNode>(child: T, ref: MiniNode | null): T {
        if (!ref) return this.appendChild(child);
        if (child.parentNode) child.parentNode.removeChild(child);
        const i = this.childNodes.indexOf(ref);
        child.parentNode = this;
        if (i < 0) this.childNodes.push(child); else this.childNodes.splice(i, 0, child);
        return child;
    }
    removeChild<T extends MiniNode>(child: T): T {
        const i = this.childNodes.indexOf(child);
        if (i >= 0) this.childNodes.splice(i, 1);
        child.parentNode = null;
        return child;
    }
    setAttribute(k: string, v: string) {
        const key = k.toLowerCase();
        const val = String(v);
        this.attrs.set(key, val);
        if (key === 'id') this.id = val;
        if (key === 'name') this.name = val;
        if (key === 'type') this.type = val;
        if (key === 'value') this.value = val;
        if (key === 'disabled') this.disabled = true;
        if (key.startsWith('data-')) {
            const prop = key.slice(5).replace(/-([a-z])/g, (_, ch: string) => ch.toUpperCase());
            this.dataset[prop] = val;
        }
    }
    removeAttribute(k: string) {
        const key = k.toLowerCase();
        this.attrs.delete(key);
        if (key === 'disabled') this.disabled = false;
        if (key === 'id') this.id = '';
    }
    getAttribute(k: string) { return this.attrs.get(k.toLowerCase()) ?? null; }
    hasAttribute(k: string) { return this.attrs.has(k.toLowerCase()); }
    addEventListener(type: string, fn: Listener) {
        let s = this.listeners.get(type);
        if (!s) { s = new Set(); this.listeners.set(type, s); }
        s.add(fn);
    }
    removeEventListener(type: string, fn: Listener) { this.listeners.get(type)?.delete(fn); }
    dispatchEvent(_ev: unknown) { return true; }
    focus() { this.ownerDocument.activeElement = this; }
    querySelector() { return null; }
    scrollTo() {}
    blur() { if (this.ownerDocument.activeElement === this) this.ownerDocument.activeElement = this.ownerDocument.body; }
    getBoundingClientRect() { return { top: 0, left: 0, right: 0, bottom: 0, width: 0, height: 0 }; }
    contains(other: MiniNode | null): boolean {
        let cur: MiniNode | null = other;
        while (cur) { if (cur === this) return true; cur = cur.parentNode; }
        return false;
    }
}

class MiniDocument {
    nodeType = 9;
    defaultView: unknown = null;
    documentElement: MiniElement;
    body: MiniElement;
    activeElement: MiniElement;
    listeners = new Map<string, Set<Listener>>();
    constructor() {
        this.documentElement = new MiniElement('html', this);
        this.body = new MiniElement('body', this);
        this.documentElement.appendChild(this.body);
        this.activeElement = this.body;
    }
    createElement(tag: string) { return new MiniElement(tag, this); }
    createElementNS(_ns: string, tag: string) { return new MiniElement(tag, this); }
    createTextNode(text: string) { return new MiniText(text, this); }
    querySelectorAll() { return []; }
    querySelector() { return null; }
    getElementById() { return null; }
    addEventListener(type: string, fn: Listener) {
        let s = this.listeners.get(type);
        if (!s) { s = new Set(); this.listeners.set(type, s); }
        s.add(fn);
    }
    removeEventListener(type: string, fn: Listener) { this.listeners.get(type)?.delete(fn); }
}

function installMiniDom() {
    const doc = new MiniDocument();
    const winListeners = new Map<string, Set<Listener>>();
    const win = {
        document: doc,
        navigator: { userAgent: 'node' },
        location: { href: 'http://localhost/', pathname: '/budget', search: '' },
        scrollY: 0,
        scrollTo: () => {},
        getComputedStyle: () => ({ position: 'static' }),
        requestAnimationFrame: (cb: FrameRequestCallback) => setTimeout(() => cb(Date.now()), 0),
        cancelAnimationFrame: (id: ReturnType<typeof setTimeout>) => clearTimeout(id),
        addEventListener: (type: string, fn: Listener) => {
            let s = winListeners.get(type);
            if (!s) { s = new Set(); winListeners.set(type, s); }
            s.add(fn);
        },
        removeEventListener: (type: string, fn: Listener) => { winListeners.get(type)?.delete(fn); },
        dispatchEvent: (ev: { type: string }) => { winListeners.get(ev.type)?.forEach(fn => fn(ev)); return true; },
        HTMLElement: MiniElement,
        HTMLIFrameElement: class extends MiniElement {},
        HTMLInputElement: MiniElement,
        HTMLTextAreaElement: MiniElement,
        HTMLSelectElement: MiniElement,
        SVGElement: MiniElement,
        Element: MiniElement,
        Node: MiniNode,
        Event: class { type: string; constructor(t: string) { this.type = t; } },
        CustomEvent: class { type: string; detail: unknown; constructor(t: string, o?: { detail?: unknown }) { this.type = t; this.detail = o?.detail; } },
    };
    doc.defaultView = win;
    // Node 20 в CI без глобального navigator (в Node 21+ он есть).
    Object.defineProperty(globalThis, 'navigator', { value: win.navigator, configurable: true, writable: true });
    Object.assign(globalThis, {
        IS_REACT_ACT_ENVIRONMENT: true,
        window: win,
        document: doc,
        HTMLElement: MiniElement,
        HTMLIFrameElement: win.HTMLIFrameElement,
        HTMLInputElement: MiniElement,
        HTMLTextAreaElement: MiniElement,
        HTMLSelectElement: MiniElement,
        SVGElement: MiniElement,
        Element: MiniElement,
        Node: MiniNode,
        requestAnimationFrame: win.requestAnimationFrame,
        cancelAnimationFrame: win.cancelAnimationFrame,
    });
    return { doc, win };
}

function walk(root: MiniElement, pred: (el: MiniElement) => boolean): MiniElement[] {
    const out: MiniElement[] = [];
    const visit = (n: MiniNode) => {
        if (n instanceof MiniElement) {
            if (pred(n)) out.push(n);
            n.childNodes.forEach(visit);
        }
    };
    visit(root);
    return out;
}

function reactProps(el: MiniElement): Record<string, unknown> {
    const key = Object.keys(el).find(k => k.startsWith('__reactProps$'));
    return key ? (el as unknown as Record<string, Record<string, unknown>>)[key] : {};
}

async function click(el: MiniElement) {
    const props = reactProps(el);
    const onClick = props.onClick as ((e: { stopPropagation: () => void; preventDefault: () => void; currentTarget: MiniElement; target: MiniElement }) => void) | undefined;
    if (!onClick) throw new Error(`Элемент <${el.tagName}> («${el.textContent}») не имеет onClick`);
    if (el.disabled) throw new Error(`Элемент <${el.tagName}> («${el.textContent}») заблокирован (disabled)`);
    await act(async () => {
        onClick({ stopPropagation: () => {}, preventDefault: () => {}, currentTarget: el, target: el });
        await Promise.resolve();
        await Promise.resolve();
    });
}

async function changeInput(el: MiniElement, nextValue: string) {
    const props = reactProps(el);
    const onChange = props.onChange as ((e: { target: { value: string }; currentTarget: { value: string } }) => void) | undefined;
    if (!onChange) throw new Error(`Поле <${el.tagName}> не имеет onChange`);
    await act(async () => {
        el.value = nextValue;
        onChange({ target: { value: nextValue }, currentTarget: { value: nextValue } });
        await Promise.resolve();
    });
}

const amountInputIn = (root: MiniElement) => {
    const el = walk(root, x => x.tagName === 'INPUT' && x.getAttribute('aria-label') === 'Сумма')[0];
    if (!el) throw new Error('Поле суммы не найдено');
    return el;
};

async function chooseRadio(root: MiniElement, text: string) {
    const label = walk(root, x => x.tagName === 'LABEL' && x.textContent.includes(text))[0];
    if (!label) throw new Error(`Радиокнопка «${text}» не найдена`);
    const radio = walk(label, x => x.tagName === 'INPUT' && x.type === 'radio')[0];
    if (!radio) throw new Error(`Input radio внутри «${text}» не найден`);
    await changeInput(radio, radio.value);
}

const flush = async () => {
    await act(async () => {
        await Promise.resolve();
        await Promise.resolve();
        await Promise.resolve();
    });
};

// ── Моки API и обёрток диалога ─────────────────────────────────────────────────────────────────────────────

const apiMocks = vi.hoisted(() => ({
    fetchEvents: vi.fn(),
    fetchEventMonths: vi.fn(),
    cycleEventPriority: vi.fn(),
    createLinkedFact: vi.fn(),
    createStandaloneFact: vi.fn(),
    createPlanWithFact: vi.fn(),
    deleteEvent: vi.fn(),
    fetchCheckpoints: vi.fn(),
    fetchAccounts: vi.fn(),
    fetchCategories: vi.fn(),
    fetchPocket: vi.fn(),
    fetchFactPreview: vi.fn(),
    fetchBookingMatches: vi.fn(),
    setFactBooking: vi.fn(),
    fetchFunds: vi.fn(),
    patchEventFact: vi.fn(),
    transferToFund: vi.fn(),
    updateEvent: vi.fn(),
    fetchHintsSettings: vi.fn(),
    updateHintsSettings: vi.fn(),
    searchEvents: vi.fn(),
}));

vi.mock('../../api', () => apiMocks);
vi.mock('react-router-dom', () => ({ useSearchParams: () => [new URLSearchParams(), vi.fn()], useLocation: () => ({ pathname: '/none' }) }));
// FormSheet — обёртка Radix Dialog на портале; в тесте рисуем inline, сохраняя role="dialog" и aria-label.
vi.mock('../FormSheet', () => ({
    default: ({ label, children }: { label: string; onClose: () => void; children: ReactNode }) => (
        <div role="dialog" aria-label={label} data-form-sheet="true">{children}</div>
    ),
}));

const { doc } = installMiniDom();
const { createRoot } = await import('react-dom/client');
const { default: PlanFactSheet } = await import('../PlanFactSheet');
const { default: Budget } = await import('../../pages/Budget');
const { default: QuickAddModal } = await import('../Fab');
const { default: EventCard } = await import('./EventCard');
const { UNDO_TOAST_MS } = await import('../UndoToast');
const { latestAllowedIso } = await import('../../lib/factDate');
const { addMonths } = await import('../../lib/quickAdd');

const TODAY = latestAllowedIso(new Date());
const [NOW_Y, NOW_M] = TODAY.split('-').map(Number);
const ym = (y: number, m: number, d: number) => `${y}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`;

/** Конец срока — всегда позже сегодня, как у бэка: 28-е число месяца с 29-го оказывалось в прошлом. */
const TERM_END = addMonths(TODAY, 1);

const POCKET: PocketResponse = {
    pocket: 50000, currentBalance: 60000, buffer: 0, checkpointDate: ym(NOW_Y, NOW_M, 1),
    horizon: { type: 'NEXT_INCOME', endDate: TERM_END, label: 'до зарплаты', fallback: false },
    minPoint: { date: TERM_END, balance: 50000, drivenBy: null },
    minPointWithForecast: null, breakdown: [],
    trajectory: [{ date: TODAY, balance: 50000, income: 0, expense: 0, balanceWithForecast: null, items: [] }],
    wishlistCandidates: [], upcoming: [], pocketAfterCreditRestore: null, pocketWithDeposits: null,
    pocketWithForecast: null, planHasExpectations: true,
};

const CATEGORIES: Category[] = [
    { id: 'food', name: 'Продукты', type: 'EXPENSE', priority: 'MEDIUM', isSystem: false, forecastEnabled: false, primaryIncome: false, systemKind: null },
    { id: 'med', name: 'Здоровье', type: 'EXPENSE', priority: 'MEDIUM', isSystem: false, forecastEnabled: false, primaryIncome: false, systemKind: null },
    { id: 'rent', name: 'Жильё', type: 'EXPENSE', priority: 'HIGH', isSystem: false, forecastEnabled: false, primaryIncome: false, systemKind: null },
];

const mkEvent = (over: Partial<FinancialEvent>): FinancialEvent => ({
    id: 'e1', date: TODAY, categoryId: 'med', categoryName: 'Здоровье', type: 'EXPENSE',
    plannedAmount: 1000, factAmount: null, status: 'PLANNED', priority: 'MEDIUM', description: null,
    rawInput: null, createdAt: `${TODAY}T09:00:00`, eventKind: 'PLAN', parentEventId: null,
    linkedFactsCount: 0, linkedFactsAmount: null, parentPlanDescription: null, ...over,
});

function mount(el: ReactElement) {
    const container = doc.createElement('div');
    doc.body.appendChild(container);
    const root = createRoot(container as unknown as Element);
    return {
        container,
        render: async (next: ReactElement = el) => { await act(async () => { root.render(next); }); await flush(); },
        unmount: async () => { await act(async () => { root.unmount(); }); if (container.parentNode) container.parentNode.removeChild(container); },
    };
}

describe('интерактивные потоки: бронь «Больше не нужно» и два быстрых ввода из ожиданий', () => {
    beforeEach(() => {
        vi.clearAllMocks();
        apiMocks.fetchPocket.mockResolvedValue(POCKET);
        apiMocks.fetchCategories.mockResolvedValue(CATEGORIES);
        apiMocks.fetchCheckpoints.mockResolvedValue([]);
        apiMocks.fetchAccounts.mockResolvedValue([]);
        apiMocks.fetchEventMonths.mockResolvedValue([NOW_M]);
        apiMocks.fetchHintsSettings.mockResolvedValue({ off: true, closed: [] });
        apiMocks.fetchFactPreview.mockResolvedValue(undefined);
        apiMocks.fetchBookingMatches.mockResolvedValue([]);
        apiMocks.deleteEvent.mockResolvedValue(undefined);
    });

    afterEach(() => {
        vi.useRealTimers();
    });

    it('бронь 1 000, частичная запись 300, «Больше не нужно»: closePlan=true без UndoToast и без обещания вернуть 1 000 одной отменой', async () => {
        const booking = mkEvent({
            id: 'bron-1', categoryId: 'rent', categoryName: 'Жильё', description: 'Связь',
            priority: 'HIGH', plannedAmount: 1000, linkedFactsAmount: 0,
        });
        apiMocks.createLinkedFact.mockResolvedValue({ ...booking, id: 'fact-bron-1', eventKind: 'FACT', factAmount: 300, parentEventId: 'bron-1' });
        const onCreated = vi.fn();
        const onClose = vi.fn();
        const m = mount(<PlanFactSheet plan={booking} name="Связь" checkpointDate={null} onClose={onClose} onCreated={onCreated} />);
        await m.render();

        // Сумма предзаполнена остатком брони (1000); вводим частичные 300.
        const amountInput = amountInputIn(m.container);
        expect(amountInput.value).toBe('1000');
        await changeInput(amountInput, '300');

        // Появился выбор «Больше не нужно»; выбираем его.
        await chooseRadio(m.container, 'Больше не нужно');

        // Сохраняем.
        const submitBtn = walk(m.container, el => el.tagName === 'BUTTON' && el.textContent.trim() === 'Записать')[0];
        await click(submitBtn);

        expect(apiMocks.createLinkedFact).toHaveBeenCalledTimes(1);
        expect(apiMocks.createLinkedFact.mock.calls[0][1]).toBe('bron-1');
        expect(apiMocks.createLinkedFact.mock.calls[0][2]).toMatchObject({ factAmount: 300, closePlan: true });
        // Критично: onCreated вызван БЕЗ Written — UndoToast не показывается, т.к. deleteEvent не восстановит plannedAmount=1000.
        expect(onCreated).toHaveBeenCalledTimes(1);
        expect(onCreated).toHaveBeenCalledWith();
        expect(onClose).toHaveBeenCalledTimes(1);
        await m.unmount();
    });

    it('в журнале «своё» брони 1 000 → 300 с «Больше не нужно» не показывает UndoToast с «Отменить»', async () => {
        const booking = mkEvent({
            id: 'bron-1', categoryId: 'rent', categoryName: 'Жильё', description: 'Связь',
            priority: 'HIGH', plannedAmount: 1000, linkedFactsAmount: 0,
        });
        apiMocks.fetchEvents.mockImplementation((start: string) =>
            Promise.resolve(start === ym(NOW_Y, NOW_M, 1) ? [booking] : []));
        apiMocks.createLinkedFact.mockResolvedValue({ ...booking, id: 'fact-bron-1', eventKind: 'FACT', factAmount: 300, parentEventId: 'bron-1' });

        const m = mount(<Budget />);
        await m.render();

        const ownBtn = walk(m.container, el => el.tagName === 'BUTTON' && el.textContent.trim() === 'своё')[0];
        expect(ownBtn).toBeDefined();
        await click(ownBtn);

        const dialog = walk(m.container, el => el.getAttribute('role') === 'dialog')[0];
        expect(dialog).toBeDefined();
        await changeInput(amountInputIn(dialog), '300');
        await chooseRadio(dialog, 'Больше не нужно');
        await click(walk(dialog, el => el.tagName === 'BUTTON' && el.textContent.trim() === 'Записать')[0]);

        // Всплывашки UndoToast нет.
        const toasts = walk(m.container, el => el.getAttribute('role') === 'status' && el.textContent.includes('Отменить'));
        expect(toasts).toHaveLength(0);
        await m.unmount();
    });

    it('бронь 1 000, частичная запись 300, «Доплачу позже» (по умолчанию): сохраняет прежнее поведение «своё» без UndoToast', async () => {
        const booking = mkEvent({
            id: 'bron-2', categoryId: 'rent', categoryName: 'Жильё', description: 'Связь',
            priority: 'HIGH', plannedAmount: 1000, linkedFactsAmount: 0,
        });
        apiMocks.createLinkedFact.mockResolvedValue({ ...booking, id: 'fact-bron-2', eventKind: 'FACT', factAmount: 300, parentEventId: 'bron-2' });
        const onCreated = vi.fn();
        const m = mount(<PlanFactSheet plan={booking} name="Связь" checkpointDate={null} onClose={vi.fn()} onCreated={onCreated} />);
        await m.render();

        await changeInput(amountInputIn(m.container), '300');
        await click(walk(m.container, el => el.tagName === 'BUTTON' && el.textContent.trim() === 'Записать')[0]);

        expect(apiMocks.createLinkedFact.mock.calls[0][2]).toMatchObject({ factAmount: 300, closePlan: undefined });
        expect(onCreated).toHaveBeenCalledWith();
        await m.unmount();
    });

    it('два быстрых ввода из ожидания по явной строке (PlanFactSheet): повторный ввод сразу, свежий таймер, «Отменить» удаляет вторую запись', async () => {
        vi.useFakeTimers();
        const dentist = mkEvent({ id: 'dentist', description: 'Стоматолог', plannedAmount: 15000 });
        const pharmacy = mkEvent({ id: 'pharmacy', description: 'Аптека', plannedAmount: 3000 });
        apiMocks.fetchEvents.mockImplementation((start: string) =>
            Promise.resolve(start === ym(NOW_Y, NOW_M, 1) ? [dentist, pharmacy] : []));
        let factSeq = 0;
        apiMocks.createLinkedFact.mockImplementation((_attempts: unknown, planId: string, dto: { factAmount: number }) =>
            Promise.resolve(mkEvent({ id: `linked-${++factSeq}`, eventKind: 'FACT', parentEventId: planId, factAmount: dto.factAmount })));

        const m = mount(<Budget />);
        await m.render();

        // В сетке 1440 выбрана первая строка «Стоматолог»; жмём «Записать» под сеткой.
        const gridRecordBtn = () => walk(m.container, el =>
            el.tagName === 'BUTTON' && el.textContent.trim() === 'Записать' && el.getAttribute('aria-label') == null)
            .find(b => !walk(m.container, d => d.getAttribute('role') === 'dialog').some(d => d.contains(b)));

        // 1-я запись: «Стоматолог» 1 200 ₽.
        await click(gridRecordBtn()!);
        let dialog = walk(m.container, el => el.getAttribute('role') === 'dialog')[0];
        expect(dialog?.getAttribute('aria-label')).toBe('Записать к ожиданию «Стоматолог»');
        let amountInput = amountInputIn(dialog);
        expect(amountInput.value).toBe('');
        await changeInput(amountInput, '1200');
        await click(walk(dialog, el => el.tagName === 'BUTTON' && el.textContent.trim() === 'Записать')[0]);

        // Форма закрыта, UndoToast 1 показан.
        expect(walk(m.container, el => el.getAttribute('role') === 'dialog')).toHaveLength(0);
        let toast = walk(m.container, el => el.getAttribute('role') === 'status' && el.textContent.includes('Отменить'))[0];
        expect(toast?.textContent).toContain('Стоматолог');

        // Прошло 5 секунд (< 8 сек), переключаемся на «Аптека» и СРАЗУ жмём «Записать» повторно!
        await act(async () => { vi.advanceTimersByTime(5000); });
        const pharmacyChip = walk(m.container, el => el.tagName === 'BUTTON' && el.textContent.includes('Аптека'))[0];
        await click(pharmacyChip);
        await click(gridRecordBtn()!);

        // 2-я форма открылась немедленно с пустой суммой и правильной строкой «Аптека».
        dialog = walk(m.container, el => el.getAttribute('role') === 'dialog')[0];
        expect(dialog?.getAttribute('aria-label')).toBe('Записать к ожиданию «Аптека»');
        amountInput = amountInputIn(dialog);
        expect(amountInput.value).toBe('');
        await changeInput(amountInput, '450');
        await click(walk(dialog, el => el.tagName === 'BUTTON' && el.textContent.trim() === 'Записать')[0]);

        expect(apiMocks.createLinkedFact.mock.calls.map(c => [c[1], c[2].factAmount])).toEqual([
            ['dentist', 1200],
            ['pharmacy', 450],
        ]);

        // Через 4 секунды после 2-й записи (итого 9 с после 1-й!) 2-я всплывашка ещё жива (таймер начат заново).
        await act(async () => { vi.advanceTimersByTime(4000); });
        toast = walk(m.container, el => el.getAttribute('role') === 'status' && el.textContent.includes('Отменить'))[0];
        expect(toast?.textContent).toContain('Аптека');

        // «Отменить» удаляет именно вторую запись (`linked-2`), первая (`linked-1`) остаётся.
        const undoBtn = walk(toast, el => el.tagName === 'BUTTON' && el.textContent.includes('Отменить'))[0];
        await click(undoBtn);
        expect(apiMocks.deleteEvent).toHaveBeenCalledTimes(1);
        expect(apiMocks.deleteEvent).toHaveBeenCalledWith('linked-2');
        expect(walk(m.container, el => el.getAttribute('role') === 'status' && el.textContent.includes('Отменить'))).toHaveLength(0);
        await m.unmount();
    });

    it('два быстрых ввода с кружка ожидания «+» (QuickAddModal) во время 8с UndoToast: форма сразу переоткрывается и «Отменить» снимает вторую запись', async () => {
        vi.useFakeTimers();
        const foodPlan = mkEvent({ id: 'food-w1', categoryId: 'food', categoryName: 'Продукты', plannedAmount: 8000 });
        apiMocks.fetchEvents.mockImplementation((start: string) =>
            Promise.resolve(start === ym(NOW_Y, NOW_M, 1) ? [foodPlan] : []));
        let standaloneSeq = 0;
        apiMocks.createStandaloneFact.mockImplementation((_attempts: unknown, dto: { factAmount: number }) =>
            Promise.resolve(mkEvent({ id: `standalone-${++standaloneSeq}`, eventKind: 'FACT', categoryId: 'food', categoryName: 'Продукты', factAmount: dto.factAmount })));

        const m = mount(<Budget />);
        await m.render();

        const circleBtn = () => walk(m.container, el => el.tagName === 'BUTTON' && el.getAttribute('aria-label') === 'Записать: Продукты')[0];

        // 1-я запись через кружок «+»: 500 ₽.
        await click(circleBtn());
        let dialog = walk(m.container, el => el.getAttribute('role') === 'dialog')[0];
        expect(dialog).toBeDefined();
        let amountInput = amountInputIn(dialog);
        await changeInput(amountInput, '500');
        await click(walk(dialog, el => el.tagName === 'BUTTON' && el.textContent.trim() === 'Записать')[0]);

        // QuickAddModal перешёл в UndoToast (8 секунд).
        expect(walk(m.container, el => el.getAttribute('role') === 'dialog')).toHaveLength(0);
        let toast = walk(m.container, el => el.getAttribute('role') === 'status' && el.textContent.includes('Отменить'))[0];
        expect(toast?.textContent).toContain('500');

        // Через 1 секунду (< 8 с) СРАЗУ снова жмём кружок «+» — старая всплывашка уходит, открывается свежая форма!
        await act(async () => { vi.advanceTimersByTime(1000); });
        await click(circleBtn());
        dialog = walk(m.container, el => el.getAttribute('role') === 'dialog')[0];
        expect(dialog).toBeDefined();
        amountInput = amountInputIn(dialog);
        expect(amountInput.value).toBe('');

        // 2-я запись: 700 ₽.
        await changeInput(amountInput, '700');
        await click(walk(dialog, el => el.tagName === 'BUTTON' && el.textContent.trim() === 'Записать')[0]);

        expect(apiMocks.createStandaloneFact).toHaveBeenCalledTimes(2);
        expect(apiMocks.createStandaloneFact.mock.calls.map(c => c[1].factAmount)).toEqual([500, 700]);

        // Всплывашка 2 показывает 700 ₽ и «Отменить» удаляет именно `standalone-2`, не трогая `standalone-1`.
        toast = walk(m.container, el => el.getAttribute('role') === 'status' && el.textContent.includes('Отменить'))[0];
        expect(toast?.textContent).toContain('700');
        await click(walk(toast, el => el.tagName === 'BUTTON' && el.textContent.includes('Отменить'))[0]);
        expect(apiMocks.deleteEvent).toHaveBeenCalledTimes(1);
        expect(apiMocks.deleteEvent).toHaveBeenCalledWith('standalone-2');

        // Таймер после закрытия не падает.
        await act(async () => { vi.advanceTimersByTime(UNDO_TOAST_MS); });
        await m.unmount();
    });

    it('уровни z-index: UndoToast (z-40) строго под FormSheet и ExpectationSheet (z-50), выше липкой шапки (z-30)', () => {
        const read = (p: string) => readFileSync(resolve(__dirname, p), 'utf8');
        const zOf = (src: string, pattern: RegExp) => {
            const m = src.match(pattern);
            expect(m, `не найден z-index по ${pattern}`).not.toBeNull();
            return Number(m![1]);
        };
        const toastZ = zOf(read('../UndoToast.tsx'), /role="status"[^>]*z-(\d+)/);
        const overlayZ = zOf(read('../FormSheet.tsx'), /Dialog\.Overlay[^>]*z-(\d+)/);
        const dialogZ = zOf(read('../FormSheet.tsx'), /Dialog\.Content[\s\S]*?z-(\d+)/);
        const sheetZ = zOf(read('./ExpectationSheet.tsx'), /fixed inset-0 z-(\d+)/);
        const stickyZ = zOf(read('../../pages/Budget.tsx'), /sticky top-0 z-(\d+)/);

        expect(toastZ).toBeGreaterThan(stickyZ);
        expect(overlayZ).toBeGreaterThan(toastZ);
        expect(dialogZ).toBeGreaterThan(toastZ);
        expect(sheetZ).toBeGreaterThan(toastZ);
    });
});


/** П3 спринта 9, решение 83: бронь в форме «+» и в карточке записи — тихо, решает человек. */
describe('интерактивные потоки: запись и бронь (П3)', () => {
    const RENT = { id: 'bron-a', name: 'Аренда', date: TODAY, plannedAmount: 40000, recorded: 0 };
    const hintIn = (root: MiniElement) => walk(root, el => el.tagName === 'BUTTON' && el.getAttribute('aria-pressed') != null
        && el.textContent.includes('брон'))[0];
    const buttonIn = (root: MiniElement, text: string) => walk(root, el => el.tagName === 'BUTTON' && el.textContent.trim() === text)[0];

    beforeEach(() => {
        vi.clearAllMocks();
        vi.useFakeTimers();
        apiMocks.fetchPocket.mockResolvedValue(POCKET);
        apiMocks.fetchCategories.mockResolvedValue(CATEGORIES);
        apiMocks.fetchAccounts.mockResolvedValue([]);
        apiMocks.fetchFactPreview.mockResolvedValue(undefined);
        apiMocks.fetchBookingMatches.mockResolvedValue([RENT]);
        apiMocks.createLinkedFact.mockResolvedValue(mkEvent({ id: 'f-linked', eventKind: 'FACT', factAmount: 40000, parentEventId: 'bron-a' }));
        apiMocks.createStandaloneFact.mockResolvedValue(mkEvent({ id: 'f-own', eventKind: 'FACT', factAmount: 40000 }));
        apiMocks.setFactBooking.mockResolvedValue(mkEvent({ eventKind: 'FACT' }));
    });
    afterEach(() => { vi.useRealTimers(); });

    const fillForm = async () => {
        const m = mount(<QuickAddModal preset={{ type: 'EXPENSE', categoryId: 'rent' }} onClose={() => {}} onSuccess={() => {}} />);
        await m.render();
        await changeInput(amountInputIn(m.container), '40000');
        await act(async () => { vi.advanceTimersByTime(300); });
        await flush();
        return m;
    };

    it('форма спрашивает о брони после паузы; строка — вопрос; касание — согласие, «Записать» пишет к брони; «Частями» прячется', async () => {
        const m = await fillForm();
        expect(apiMocks.fetchBookingMatches).toHaveBeenCalledTimes(1);
        expect(apiMocks.fetchBookingMatches.mock.calls[0][0]).toEqual({ categoryId: 'rent', date: TODAY, type: 'EXPENSE', amount: 40000 });
        expect(hintIn(m.container).textContent).toContain('Похоже на бронь «Аренда»');
        expect(hintIn(m.container).getAttribute('aria-pressed')).toBe('false');
        expect(m.container.textContent).toContain('Частями');

        await click(hintIn(m.container));
        expect(hintIn(m.container).getAttribute('aria-pressed')).toBe('true');
        expect(hintIn(m.container).textContent).toContain('Оплата брони «Аренда»');
        expect(m.container.textContent).toContain('Трата встанет к брони «Аренда» — «Свободно» не изменится.');
        expect(m.container.textContent).not.toContain('Частями');

        await click(buttonIn(m.container, 'Записать'));
        expect(apiMocks.createStandaloneFact).not.toHaveBeenCalled();
        expect(apiMocks.createLinkedFact).toHaveBeenCalledTimes(1);
        expect(apiMocks.createLinkedFact.mock.calls[0][1]).toBe('bron-a');
        expect(apiMocks.createLinkedFact.mock.calls[0][2]).toMatchObject({ date: TODAY, factAmount: 40000 });
        await m.unmount();
    });

    it('не тронул строку — обычная запись, как сейчас; второе касание снимает согласие', async () => {
        const m = await fillForm();
        await click(hintIn(m.container));
        await click(hintIn(m.container));
        expect(hintIn(m.container).getAttribute('aria-pressed')).toBe('false');
        await click(buttonIn(m.container, 'Записать'));
        expect(apiMocks.createLinkedFact).not.toHaveBeenCalled();
        expect(apiMocks.createStandaloneFact).toHaveBeenCalledTimes(1);
        await m.unmount();
    });


    it('сменил сумму — прежняя подсказка уходит сразу, не дожидаясь ответа; «Частями» — подсказки нет', async () => {
        const m = await fillForm();
        expect(hintIn(m.container)).toBeDefined();
        await changeInput(amountInputIn(m.container), '1500');
        expect(hintIn(m.container)).toBeUndefined();
        await act(async () => { vi.advanceTimersByTime(300); });
        await flush();
        expect(hintIn(m.container)).toBeDefined();
        const flag = walk(m.container, el => el.tagName === 'INPUT' && el.type === 'checkbox')[0];
        await act(async () => {
            (reactProps(flag).onChange as (e: unknown) => void)({ target: { checked: true }, currentTarget: { checked: true } });
        });
        await act(async () => { vi.advanceTimersByTime(300); });
        await flush();
        expect(hintIn(m.container)).toBeUndefined();
        await m.unmount();
    });
    it('принятая подсказка держится, пока сервер переспрашивает после правки: «Записать» сразу — к брони', async () => {
        const m = await fillForm();
        await click(hintIn(m.container));
        await changeInput(amountInputIn(m.container), '39000');
        expect(hintIn(m.container).getAttribute('aria-pressed')).toBe('true');
        await click(buttonIn(m.container, 'Записать'));
        expect(apiMocks.createStandaloneFact).not.toHaveBeenCalled();
        expect(apiMocks.createLinkedFact.mock.calls[0][1]).toBe('bron-a');
        expect(apiMocks.createLinkedFact.mock.calls[0][2]).toMatchObject({ factAmount: 39000 });
        await m.unmount();
    });

    it('принятую бронь новый ответ не называет — согласие уходит, запись обычная', async () => {
        const m = await fillForm();
        await click(hintIn(m.container));
        apiMocks.fetchBookingMatches.mockResolvedValue([]);
        await changeInput(amountInputIn(m.container), '1500');
        await act(async () => { vi.advanceTimersByTime(300); });
        await flush();
        expect(hintIn(m.container)).toBeUndefined();
        await click(buttonIn(m.container, 'Записать'));
        expect(apiMocks.createLinkedFact).not.toHaveBeenCalled();
        expect(apiMocks.createStandaloneFact).toHaveBeenCalledTimes(1);
        await m.unmount();
    });

    it('согласие не залипает: подсказка ушла и вернулась — снова вопрос, не принятая (ревью Gemini)', async () => {
        const m = await fillForm();
        await click(hintIn(m.container));
        apiMocks.fetchBookingMatches.mockResolvedValue([]);
        await changeInput(amountInputIn(m.container), '1500');
        await act(async () => { vi.advanceTimersByTime(300); });
        await flush();
        expect(hintIn(m.container)).toBeUndefined();
        apiMocks.fetchBookingMatches.mockResolvedValue([RENT]);
        await changeInput(amountInputIn(m.container), '40000');
        await act(async () => { vi.advanceTimersByTime(300); });
        await flush();
        expect(hintIn(m.container).getAttribute('aria-pressed')).toBe('false');
        await click(buttonIn(m.container, 'Записать'));
        expect(apiMocks.createLinkedFact).not.toHaveBeenCalled();
        await m.unmount();
    });

    it('согласие не залипает и когда сумму стёрли или бэк не ответил', async () => {
        const m = await fillForm();
        await click(hintIn(m.container));
        await changeInput(amountInputIn(m.container), '');
        await changeInput(amountInputIn(m.container), '40000');
        await act(async () => { vi.advanceTimersByTime(300); });
        await flush();
        expect(hintIn(m.container).getAttribute('aria-pressed')).toBe('false');

        await click(hintIn(m.container));
        apiMocks.fetchBookingMatches.mockRejectedValueOnce(new Error('сеть'));
        await changeInput(amountInputIn(m.container), '39000');
        await act(async () => { vi.advanceTimersByTime(300); });
        await flush();
        expect(hintIn(m.container)).toBeUndefined();
        await changeInput(amountInputIn(m.container), '40000');
        await act(async () => { vi.advanceTimersByTime(300); });
        await flush();
        expect(hintIn(m.container).getAttribute('aria-pressed')).toBe('false');
        await m.unmount();
    });

    it('правка записи — подсказки нет: привязка у записанной — из карточки', async () => {
        const fact = mkEvent({ id: 'f1', eventKind: 'FACT', factAmount: 40000, plannedAmount: null, categoryId: 'rent', priority: 'HIGH' });
        const m = mount(<QuickAddModal edit={{ event: fact, scope: 'THIS' }} onClose={() => {}} onSuccess={() => {}} />);
        await m.render();
        await act(async () => { vi.advanceTimersByTime(300); });
        await flush();
        expect(apiMocks.fetchBookingMatches).not.toHaveBeenCalled();
        expect(hintIn(m.container)).toBeUndefined();
        await m.unmount();
    });

    it('похожей брони нет — строки нет', async () => {
        apiMocks.fetchBookingMatches.mockResolvedValue([]);
        const m = await fillForm();
        expect(hintIn(m.container)).toBeUndefined();
        await m.unmount();
    });

    const card = (e: FinancialEvent) => (
        <EventCard event={e} today={TODAY} onClose={() => {}} onEdit={() => {}} onPaid={() => {}} onOwn={() => {}} onWritten={() => {}} />
    );

    it('карточка записи без брони: «Это оплата брони …?» — касание привязывает', async () => {
        const fact = mkEvent({ id: 'f1', eventKind: 'FACT', factAmount: 40000, plannedAmount: null, categoryId: 'rent', priority: 'HIGH' });
        const m = mount(card(fact));
        await m.render();
        await flush();
        expect(apiMocks.fetchBookingMatches.mock.calls[0][0]).toEqual({ categoryId: 'rent', date: TODAY, type: 'EXPENSE', amount: 40000 });
        const ask = walk(m.container, el => el.tagName === 'BUTTON' && el.textContent.includes('Это оплата брони «Аренда»'))[0];
        await click(ask);
        expect(apiMocks.setFactBooking).toHaveBeenCalledWith('f1', 'bron-a');
        // До перечитывания прежние строки уже не нажать: вторым касанием запись ушла бы к другой брони (ревью Gemini).
        expect(walk(m.container, el => el.tagName === 'BUTTON' && el.textContent.includes('Это оплата брони'))).toHaveLength(0);
        // Привязка прошла — карточка перечитана записью по брони: вопроса больше нет, есть «отвязать».
        await m.render(card({ ...fact, parentEventId: 'bron-a', parentPlanPriority: 'HIGH', parentPlanDescription: 'Аренда' }));
        expect(walk(m.container, el => el.tagName === 'BUTTON' && el.textContent.includes('Это оплата брони'))).toHaveLength(0);
        expect(buttonIn(m.container, 'отвязать')).toBeDefined();
        await m.unmount();
    });

    it('карточка записи по брони: «отвязать» — запись снова без брони; о похожих бронях не спрашивает', async () => {
        const fact = mkEvent({
            id: 'f1', eventKind: 'FACT', factAmount: 40000, plannedAmount: null, categoryId: 'rent', priority: 'HIGH',
            parentEventId: 'bron-a', parentPlanPriority: 'HIGH', parentPlanDescription: 'Аренда',
        });
        const m = mount(card(fact));
        await m.render();
        await flush();
        expect(apiMocks.fetchBookingMatches).not.toHaveBeenCalled();
        await click(buttonIn(m.container, 'отвязать'));
        expect(apiMocks.setFactBooking).toHaveBeenCalledWith('f1', null);
        await m.unmount();
    });
});
