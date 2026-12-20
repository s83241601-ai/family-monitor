import type { Config } from 'tailwindcss';

const config: Config = {
  content: ['./app/**/*.{ts,tsx}', './components/**/*.{ts,tsx}'],
  theme: {
    extend: {
      colors: {
        brand: {
          50: '#eef7f6',
          100: '#d5ece9',
          500: '#12857c',
          600: '#0f6f68',
          700: '#0d5a55',
          900: '#0a3431',
        },
      },
    },
  },
  plugins: [],
};

export default config;
