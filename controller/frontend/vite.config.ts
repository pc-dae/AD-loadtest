import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// Built by Maven (frontend-maven-plugin) into the controller jar, which serves it at /.
// `npm run dev` proxies the API to a controller on localhost:8080.
export default defineConfig({
  plugins: [react()],
  build: {
    outDir: '../target/classes/public',
    emptyOutDir: true,
  },
  server: {
    proxy: {
      '/api': 'http://localhost:8080',
      '/results': 'http://localhost:8080',
    },
  },
});
