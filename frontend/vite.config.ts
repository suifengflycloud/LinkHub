import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';

export default defineConfig({
  plugins: [react(), tailwindcss()],
  build: {
    rollupOptions: {
      output: {
        manualChunks: {
          react: ['react', 'react-dom', 'zustand'],
          editor: ['@monaco-editor/react', 'sql-formatter'],
          terminal: ['@xterm/xterm', '@xterm/addon-fit', '@xterm/addon-web-links', '@xterm/addon-webgl'],
          grid: ['@tanstack/react-virtual'],
          flow: ['@xyflow/react'],
        },
      },
    },
  },
  server: {
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:18420',
        changeOrigin: true,
      },
      '/ws': {
        target: 'ws://127.0.0.1:18420',
        ws: true,
      },
    },
  },
});
