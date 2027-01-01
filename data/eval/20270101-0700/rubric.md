# Relevance grades for a technology-discovery search box

Each block is a search query and the items a search could show, in alphabetical order.
Use the short description and what you know about the product. Grade each item for that query:

- 3: an ideal result. Most developers asking this would be glad to see it near the top.
- 2: a good result. It does fit the request, though it is not among the best known or best fits.
- 1: loosely related. Same field or a building block, but it does not answer the request.
- 0: wrong, unrelated, or unknown to you with a description that does not fit.

How to read the query:
- "X alternative", "something like X", "X vs": the item must be able to take X's place for the stated use. X itself is 0. Add-ons, clients, plugins and libraries for X are 0. If the query adds a condition ("in rust", "self hosted", "for mobile"), an item that clearly breaks it gets at most 1.
- A job to be done: the item must do that job, or be a standard part of doing it.
- "new", "best", "popular", "trending" in a category: the item must belong to the category. Old or abandoned products in the category get at most 1.
- "who made X", "X origin": X itself is 3, its maker (person, company, foundation) is 3, a sibling product is at most 1.
- "projects by Y": Y's own products are 3 or 2, Y itself is 2, products only used by Y are 0.

Grade each item on its own. Do not reward an item for sounding similar, and do not lower grades because many items fit.
Names are as stored in a catalog: a duplicate under another name gets the same grade as the original.
