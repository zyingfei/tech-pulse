export interface SearchDeepLink {
  provider: 'google' | 'duckduckgo' | 'bing';
  query: string;
}

export const toSearchUrl = ({ provider, query }: SearchDeepLink): string => {
  const encoded = encodeURIComponent(query.trim());
  if (provider === 'duckduckgo') {
    return `https://duckduckgo.com/?q=${encoded}`;
  }
  if (provider === 'bing') {
    return `https://www.bing.com/search?q=${encoded}`;
  }
  return `https://www.google.com/search?q=${encoded}`;
};
