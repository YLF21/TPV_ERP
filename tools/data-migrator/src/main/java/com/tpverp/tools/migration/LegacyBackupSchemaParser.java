package com.tpverp.tools.migration;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

final class LegacyBackupSchemaParser {

    private static final Set<String> CONSTRAINT_PREFIXES = Set.of(
            "PRIMARY", "KEY", "INDEX", "UNIQUE", "CONSTRAINT", "FULLTEXT", "SPATIAL", "FOREIGN", "CHECK");

    private LegacyBackupSchemaParser() {
    }

    static LegacyBackupSchema parse(byte[] xml) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler() {
                @Override
                public void error(SAXParseException exception) throws SAXParseException {
                    throw exception;
                }

                @Override
                public void fatalError(SAXParseException exception) throws SAXParseException {
                    throw exception;
                }
            });
            var document = builder.parse(new ByteArrayInputStream(xml));
            String databaseVersion = text(document.getDocumentElement(), "DBVersion");
            var tables = new LinkedHashMap<String, List<String>>();
            var nodes = document.getElementsByTagName("Table");
            for (int index = 0; index < nodes.getLength(); index++) {
                var table = (Element) nodes.item(index);
                String name = table.getAttribute("Name").trim().toLowerCase(Locale.ROOT);
                String createSql = table.getAttribute("CreateSQL");
                if (!name.isEmpty() && !createSql.isEmpty()) {
                    List<String> columns = columns(createSql);
                    if (columns.isEmpty()) {
                        throw new IllegalArgumentException("STRU.XML contiene una tabla sin columnas");
                    }
                    if (tables.putIfAbsent(name, columns) != null) {
                        throw new IllegalArgumentException("STRU.XML contiene una tabla duplicada");
                    }
                }
            }
            if (tables.isEmpty()) {
                throw new IllegalArgumentException("STRU.XML no contiene tablas");
            }
            return new LegacyBackupSchema(databaseVersion, tables);
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalArgumentException("STRU.XML no es valido", exception);
        }
    }

    private static List<String> columns(String createSql) {
        var columns = new ArrayList<String>();
        for (String rawDefinition : definitions(tableBody(createSql))) {
            String definition = rawDefinition.strip();
            if (definition.isEmpty()) {
                continue;
            }
            String first = firstToken(definition);
            if (CONSTRAINT_PREFIXES.contains(first.toUpperCase(Locale.ROOT))) {
                continue;
            }
            if (first.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                columns.add(first);
            }
        }
        return List.copyOf(columns);
    }

    private static String tableBody(String createSql) {
        int start = createSql.indexOf('(');
        if (start < 0) {
            throw new IllegalArgumentException("La definicion de una tabla no contiene columnas");
        }
        int depth = 0;
        char quote = 0;
        boolean escaped = false;
        for (int index = start; index < createSql.length(); index++) {
            char current = createSql.charAt(index);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (quote != 0) {
                if (current == '\\') {
                    escaped = true;
                } else if (current == quote) {
                    if (index + 1 < createSql.length() && createSql.charAt(index + 1) == quote) {
                        index++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }
            if (current == '\'' || current == '"' || current == '`') {
                quote = current;
            } else if (current == '(') {
                depth++;
            } else if (current == ')' && --depth == 0) {
                return createSql.substring(start + 1, index);
            }
        }
        throw new IllegalArgumentException("La definicion de una tabla no esta cerrada");
    }

    private static List<String> definitions(String body) {
        var result = new ArrayList<String>();
        int start = 0;
        int depth = 0;
        char quote = 0;
        boolean escaped = false;
        for (int index = 0; index < body.length(); index++) {
            char current = body.charAt(index);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (quote != 0) {
                if (current == '\\') {
                    escaped = true;
                } else if (current == quote) {
                    if (index + 1 < body.length() && body.charAt(index + 1) == quote) {
                        index++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }
            if (current == '\'' || current == '"' || current == '`') {
                quote = current;
            } else if (current == '(') {
                depth++;
            } else if (current == ')') {
                depth--;
            } else if (current == ',' && depth == 0) {
                result.add(body.substring(start, index));
                start = index + 1;
            }
        }
        result.add(body.substring(start));
        return result;
    }

    private static String firstToken(String definition) {
        if (definition.charAt(0) != '`') {
            return definition.split("\\s+", 2)[0];
        }
        var identifier = new StringBuilder();
        for (int index = 1; index < definition.length(); index++) {
            char current = definition.charAt(index);
            if (current != '`') {
                identifier.append(current);
            } else if (index + 1 < definition.length() && definition.charAt(index + 1) == '`') {
                identifier.append('`');
                index++;
            } else {
                return identifier.toString();
            }
        }
        throw new IllegalArgumentException("Un identificador de columna no esta cerrado");
    }

    private static String text(Element root, String tagName) {
        var nodes = root.getElementsByTagName(tagName);
        return nodes.getLength() == 0 ? null : nodes.item(0).getTextContent().trim();
    }
}
