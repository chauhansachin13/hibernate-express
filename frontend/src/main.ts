import '@fontsource-variable/manrope/wght.css';
import '@fontsource/barlow-condensed/latin-700.css';
import '@fontsource/barlow-condensed/latin-800.css';
import './styles/main.css';
import { App } from './app';

// A shared ride link (/?watch=<token>) opens the page for following someone else's bus; anything
// else is the app itself. The token is only ever letters, digits, "-" and "_".
const watching = new URLSearchParams(location.search).get('watch');
if (watching && /^[\w-]{16,64}$/.test(watching)) {
  void import('./watch').then(({ WatchApp }) => new WatchApp(watching).start());
} else {
  new App().start();
}
