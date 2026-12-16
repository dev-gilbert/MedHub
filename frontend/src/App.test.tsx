import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import App from './App';

describe('MedHub organization portal', () => {
  it('renders the identity configuration guidance when OIDC is not configured', () => {
    const html = renderToStaticMarkup(createElement(App));
    expect(html).toContain('MedHub');
    expect(html).toContain('Connect MedHub to Keycloak.');
  });
});
