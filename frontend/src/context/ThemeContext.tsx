import { createContext, useContext, useEffect, useLayoutEffect, useState, type ReactNode } from 'react';
import { ThemeId } from '../types';

interface ThemeDefinition {
  id: ThemeId;
  name: string;
  isLight: boolean;
  bgClass: string;
  cardClass: string;
}

// Сохраняем старые ключи, чтобы выбранная тема не сбросилась после обновления.
export const THEMES: ThemeDefinition[] = [
  { id: 'liquid-glass-light', name: 'Светлая', isLight: true, bgClass: 'bg-theme-bg', cardClass: 'surface' },
  { id: 'liquid-glass-dark', name: 'Тёмная', isLight: false, bgClass: 'bg-theme-bg', cardClass: 'surface' },
];

interface ThemeContextType {
  theme: ThemeId;
  setTheme: (theme: ThemeId) => void;
  currentThemeDef: ThemeDefinition;
  moscowToday: Date;
  newYearEnabled: boolean;
  setNewYearEnabled: (enabled: boolean) => void;
}

const ThemeContext = createContext<ThemeContextType | undefined>(undefined);
const NEW_YEAR_KEY = 'konyaevo_season';

const DAY_MS = 86_400_000;
const moscowDay = () => Math.floor((Date.now() + 3 * 3_600_000) / DAY_MS);

export function ThemeProvider({ children }: { children: ReactNode }) {
  const [theme, setThemeState] = useState<ThemeId>(() =>
    localStorage.getItem('konyaevo_theme') === 'liquid-glass-light' ? 'liquid-glass-light' : 'liquid-glass-dark');
  const currentThemeDef = THEMES.find((item) => item.id === theme)!;
  const [day, setDay] = useState(moscowDay);
  const moscowToday = new Date(day * DAY_MS);
  const [newYearEnabled, setNewYearState] = useState(() => {
    try { return localStorage.getItem(NEW_YEAR_KEY) !== 'off'; } catch { return true; }
  });

  useEffect(() => {
    const refresh = () => setDay(moscowDay());
    const timer = window.setInterval(refresh, 60_000);
    document.addEventListener('visibilitychange', refresh);
    return () => { window.clearInterval(timer); document.removeEventListener('visibilitychange', refresh); };
  }, []);

  const setNewYearEnabled = (enabled: boolean) => {
    setNewYearState(enabled);
    try { localStorage.setItem(NEW_YEAR_KEY, enabled ? 'on' : 'off'); } catch { /* Выбор действует до закрытия. */ }
  };

  const setTheme = (value: ThemeId) => {
    setThemeState(value);
    localStorage.setItem('konyaevo_theme', value);
  };

  useLayoutEffect(() => {
    document.documentElement.classList.toggle('theme-light', currentThemeDef.isLight);
    document.documentElement.classList.toggle('theme-dark', !currentThemeDef.isLight);
    document.documentElement.classList.toggle('season-newyear', newYearEnabled);
    document.documentElement.style.colorScheme = currentThemeDef.isLight ? 'light' : 'dark';
    const background = currentThemeDef.isLight
      ? (newYearEnabled ? '#f1f6fb' : '#f8fafc')
      : (newYearEnabled ? '#060b16' : '#090a0b');
    document.documentElement.style.backgroundColor = background;
    document.body.style.backgroundColor = background;
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content', background);
    const tg = window.Telegram?.WebApp;
    const applyColor = (method: string, version: string) => {
      try {
        if (tg?.isVersionAtLeast?.(version)) tg[method]?.(background);
      } catch {
        // Старые клиенты могут не поддерживать окрашивание оболочки.
      }
    };
    applyColor('setBackgroundColor', '6.1');
    applyColor('setHeaderColor', '6.9');
    applyColor('setBottomBarColor', '7.10');
    document.body.style.color = currentThemeDef.isLight ? '#18202c' : '#eef0f4';
  }, [currentThemeDef, newYearEnabled]);

  return <ThemeContext.Provider value={{ theme, setTheme, currentThemeDef, moscowToday, newYearEnabled, setNewYearEnabled }}>{children}</ThemeContext.Provider>;
}

export function useTheme() {
  const context = useContext(ThemeContext);
  if (!context) throw new Error('ThemeProvider не подключён');
  return context;
}
