import { ChevronRight, Snowflake } from 'lucide-react';
import { Mascot } from './Mascot';
import { useTelegram } from '../hooks/useTelegram';
import { useTheme } from '../context/ThemeContext';

// Снежинки раскиданы детерминированно: при перерисовке не прыгают.
const FLAKES = Array.from({ length: 24 }, (_, i) => {
  const r = (n: number) => ((Math.sin(i * 12.9898 + n * 78.233) * 43758.5453) % 1 + 1) % 1;
  return { left: r(1) * 100, size: 2 + r(2) * 3.2, delay: -r(3) * 14, duration: 9 + r(4) * 9, drift: (r(5) - .5) * 40, opacity: .35 + r(6) * .5 };
});

/** Гирлянда сверху и снег поверх фона. Только украшение: не перехватывает нажатия. */
export function NewYearDecor() {
  const { newYearEnabled } = useTheme();
  if (!newYearEnabled) return null;
  return <div className="ny-decor" aria-hidden="true">
    <div className="ny-garland" />
    <div className="ny-snow">{FLAKES.map((flake, i) => <i key={i} style={{
      left: `${flake.left}%`, width: flake.size, height: flake.size, opacity: flake.opacity,
      animationDelay: `${flake.delay}s`, animationDuration: `${flake.duration}s`, ['--drift' as string]: `${flake.drift}px`,
    }} />)}</div>
  </div>;
}

/** Карточка сезона на экране Парыча: обратный отсчёт и праздничный облик. */
export function NewYearBanner({ onLooks }: { onLooks: () => void }) {
  const { newYearEnabled, moscowToday } = useTheme();
  if (!newYearEnabled) return null;
  const month = moscowToday.getUTCMonth();
  const days = month === 11 ? 32 - moscowToday.getUTCDate() : 0;
  return <section className="ny-banner surface">
    <div className="ny-banner-figure"><Mascot size={84} look="newyear" pose="wave" mood="happy" extra={['snow']} /></div>
    <div className="min-w-0">
      <p className="ny-banner-kicker">Новогодний сезон</p>
      {days > 0 && <p className="ny-banner-title">До Нового года <b className="font-unbounded">{days}</b> {plural(days)}</p>}
      {month === 0 && <p className="ny-banner-title">С Новым годом!</p>}
      <button className="ny-banner-link" type="button" onClick={onLooks}>
        Выбрать бесплатный облик <ChevronRight size={14} aria-hidden="true" />
      </button>
    </div>
  </section>;
}

const plural = (n: number) => n % 10 === 1 && n % 100 !== 11 ? 'день' : [2, 3, 4].includes(n % 10) && ![12, 13, 14].includes(n % 100) ? 'дня' : 'дней';

/** Строка в профиле: выключить украшения, если мешают. */
export function NewYearRow() {
  const { newYearEnabled: enabled, setNewYearEnabled } = useTheme();
  const { haptic } = useTelegram();
  return <div className="settings-group mb-4"><label className="settings-row cursor-pointer">
    <span className="icon-badge"><Snowflake size={20} aria-hidden="true" /></span>
    <span id="new-year-setting" className="flex-1 min-w-0 text-sm font-semibold leading-snug">Новогоднее оформление</span>
    <input type="checkbox" role="switch" className="mascot-switch" aria-labelledby="new-year-setting"
      checked={enabled}
      onChange={event => { haptic.selection(); setNewYearEnabled(event.currentTarget.checked); }} />
  </label></div>;
}
