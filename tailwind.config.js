/** @type {import('tailwindcss').Config} */
module.exports = {
  darkMode: 'class',
  content: [
    './Index.html'
  ],
  theme: {
    extend: {
      fontFamily: {
        display: ['Outfit', 'Segoe UI', 'Roboto', 'system-ui', '-apple-system', 'sans-serif'],
        sans: ['Plus Jakarta Sans', 'Segoe UI', 'Roboto', 'system-ui', '-apple-system', 'sans-serif'],
      },
      colors: {
        obsidian: '#070913',
        surface: '#0f1424',
        neon: {
          purple: '#8b5cf6',
          cyan: '#06b6d4',
          emerald: '#10b981',
          amber: '#f59e0b',
          rose: '#f43f5e'
        }
      }
    }
  },
  plugins: []
};
