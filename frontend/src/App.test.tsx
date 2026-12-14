import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import App from './App';

describe('MedHub application shell', () => {
  it('renders the product identity and foundation state', () => {
    const html = renderToStaticMarkup(createElement(App));

    expect(html).toContain('MedHub');
    expect(html).toContain('A clearer foundation for better care.');
    expect(html).toContain('Development workspace');
  });
});
