// Entry point: mounts the single-page dashboard into #root in index.html.
// StrictMode double-invokes effects in development only, which is why the
// polling effect in App.tsx cleans up its timer.
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import App from './App';
import './styles.css';

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
