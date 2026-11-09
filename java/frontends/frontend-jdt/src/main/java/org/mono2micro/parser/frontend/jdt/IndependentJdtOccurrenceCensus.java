package org.mono2micro.parser.frontend.jdt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.core.dom.*;
import org.mono2micro.parser.frontend.IndependentJavaOccurrence;
import org.mono2micro.parser.frontend.IndependentJavaOccurrenceCensus;
import org.mono2micro.parser.source.SourceDocument;
import org.mono2micro.parser.source.SourceSpan;

/**
 * Source-byte/JDT census deliberately separate from {@link JdtUnitMapper}. It does not read mapper
 * candidates, coverage, or emitted records and does not invoke mapper helper methods.
 */
public final class IndependentJdtOccurrenceCensus {
    private IndependentJdtOccurrenceCensus() { }

    public static IndependentJavaOccurrenceCensus parse(
            String subjectId, SourceDocument source, int languageLevel) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setSource(source.text().toCharArray());
        parser.setUnitName(source.fileId() + ".java");
        parser.setStatementsRecovery(true);
        parser.setBindingsRecovery(true);
        parser.setResolveBindings(false);
        @SuppressWarnings("unchecked") Map<String, String> options = JavaCore.getOptions();
        JavaCore.setComplianceOptions(languageLevel == 8 ? "1.8" : Integer.toString(languageLevel), options);
        parser.setCompilerOptions(options);
        CompilationUnit unit = (CompilationUnit) parser.createAST(null);
        return census(subjectId, source, unit);
    }

    public static IndependentJavaOccurrenceCensus census(
            String subjectId, SourceDocument source, CompilationUnit unit) {
        Collector collector = new Collector(source, unit);
        List<IndependentJavaOccurrence> occurrences = collector.collect();
        boolean errors = false;
        for (IProblem problem : unit.getProblems()) errors |= problem.isError();
        return new IndependentJavaOccurrenceCensus(
                IndependentJavaOccurrenceCensus.CONTRACT_VERSION,
                subjectId,
                source.fileId(),
                errors ? "PARSED_WITH_ERRORS" : "PARSED",
                occurrences);
    }

    /**
     * Applies the unchanged request's optional base-family selection to an independent traversal.
     * No mapper candidates, tokens or observed counts participate. The full-census API above
     * remains unchanged for complete Java profiles and independent inventory callers.
     */
    static IndependentJavaOccurrenceCensus census(String subjectId, SourceDocument source,
            CompilationUnit unit, boolean fields, boolean lexical, boolean invocations, boolean comments) {
        IndependentJavaOccurrenceCensus full = census(subjectId, source, unit);
        return new IndependentJavaOccurrenceCensus(full.contractVersion(), full.subjectId(), full.fileId(),
                full.parseStatus(), full.occurrences().stream().filter(value -> switch (value.family()) {
                    case "lexical.identifier" -> lexical && (fields || !value.exactKind().equals("FIELD"));
                    case "declaration" -> fields || !value.exactKind().equals("FIELD_DETAIL");
                    case "invocation" -> invocations;
                    case "comment" -> comments;
                    default -> true;
                }).toList());
    }

    private static final class Collector {
        private final SourceDocument source;
        private final CompilationUnit unit;
        private final List<IndependentJavaOccurrence> output = new ArrayList<>();
        private final IdentityHashMap<ASTNode, String> declarationAnchors = new IdentityHashMap<>();
        private final IdentityHashMap<Type, Boolean> specializedTypes = new IdentityHashMap<>();
        private final Set<String> initializerExecutables = new HashSet<>();

        private Collector(SourceDocument source, CompilationUnit unit) {
            this.source = source;
            this.unit = unit;
        }

        private List<IndependentJavaOccurrence> collect() {
            indexDeclarationAnchors();
            collectDeclarationsAndLexical();
            collectInvocations();
            collectStructuralRelations();
            collectAnnotations();
            collectComments();
            collectImplicitConstructors();
            collectAnonymousConstructorTerminals();
            return output;
        }

        private void indexDeclarationAnchors() {
            unit.accept(new ASTVisitor() {
                @Override public boolean visit(TypeDeclaration node) {
                    put(node, anchor("TYPE", node.getName())); return true;
                }
                @Override public boolean visit(EnumDeclaration node) {
                    put(node, anchor("TYPE", node.getName())); return true;
                }
                @Override public boolean visit(RecordDeclaration node) {
                    put(node, anchor("TYPE", node.getName())); return true;
                }
                @Override public boolean visit(AnnotationTypeDeclaration node) {
                    put(node, anchor("TYPE", node.getName())); return true;
                }
                @Override public boolean visit(AnonymousClassDeclaration node) {
                    if (node.getParent() instanceof ClassInstanceCreation creation)
                        put(node, anchor("ANONYMOUS_TYPE", creation));
                    return true;
                }
                @Override public boolean visit(MethodDeclaration node) {
                    put(node, anchor("EXECUTABLE", node.getName())); return true;
                }
                @Override public boolean visit(AnnotationTypeMemberDeclaration node) {
                    put(node, anchor("EXECUTABLE", node.getName())); return true;
                }
                @Override public boolean visit(FieldDeclaration node) {
                    for (Object value : node.fragments()) {
                        VariableDeclarationFragment fragment = (VariableDeclarationFragment) value;
                        put(fragment, anchor("FIELD", fragment.getName()));
                    }
                    return true;
                }
                @Override public boolean visit(EnumConstantDeclaration node) {
                    put(node, anchor("FIELD", node.getName())); return true;
                }
                @Override public boolean visit(SingleVariableDeclaration node) {
                    String kind = node.getParent() instanceof RecordDeclaration
                            ? "RECORD_COMPONENT" : node.getParent() instanceof MethodDeclaration
                            || node.getParent() instanceof LambdaExpression ? "PARAMETER" : "LOCAL";
                    put(node, anchor(kind, node.getName()));
                    return true;
                }
                @Override public boolean visit(VariableDeclarationFragment node) {
                    if (!(node.getParent() instanceof FieldDeclaration))
                        put(node, anchor("LOCAL", node.getName()));
                    return true;
                }
                @Override public boolean visit(PackageDeclaration node) {
                    put(node, anchor("PACKAGE", node.getName())); return true;
                }
                @Override public boolean visit(PrimitiveType node) { putTypeUse(node); return true; }
                @Override public boolean visit(SimpleType node) { putTypeUse(node); return true; }
                @Override public boolean visit(QualifiedType node) { putTypeUse(node); return true; }
                @Override public boolean visit(NameQualifiedType node) { putTypeUse(node); return true; }
                @Override public boolean visit(WildcardType node) { putTypeUse(node); return true; }
                @Override public boolean visit(ArrayType node) { putTypeUse(node); return true; }
                @Override public boolean visit(ParameterizedType node) { putTypeUse(node); return true; }
                private void putTypeUse(Type node) {
                    if (node instanceof AnnotatableType value && !value.annotations().isEmpty())
                        put(node, anchor("TYPE_USE", node));
                }
                @Override public boolean visit(org.eclipse.jdt.core.dom.TypeParameter node) {
                    put(node, anchor("TYPE_PARAMETER", node.getName())); return true;
                }
                private void put(ASTNode node, String value) { declarationAnchors.put(node, value); }
            });
        }

        private void collectDeclarationsAndLexical() {
            unit.accept(new ASTVisitor() {
                @Override public boolean visit(org.eclipse.jdt.core.dom.TypeParameter node) {
                    declaration("TYPE_PARAMETER", node, node.getName(), parentOwner(node)); return true;
                }
                @Override public boolean visit(TypeDeclaration node) {
                    declaration("TYPE_DETAIL", node, node.getName(), nativeTypeOwner(node));
                    lexical("TYPE", node.getName(), self(node));
                    return true;
                }
                @Override public boolean visit(EnumDeclaration node) {
                    declaration("TYPE_DETAIL", node, node.getName(), nativeTypeOwner(node));
                    lexical("TYPE", node.getName(), self(node));
                    return true;
                }
                @Override public boolean visit(RecordDeclaration node) {
                    declaration("TYPE_DETAIL", node, node.getName(), nativeTypeOwner(node));
                    lexical("TYPE", node.getName(), self(node));
                    for (Object value : node.recordComponents()) {
                        SingleVariableDeclaration component = (SingleVariableDeclaration) value;
                        if (hasExplicitRecordAccessor(node, component)) continue;
                        synthetic("declaration", "EXECUTABLE_DETAIL", "RECORD_ACCESSOR",
                                self(node), component.getName().getIdentifier());
                    }
                    return true;
                }
                @Override public boolean visit(AnnotationTypeDeclaration node) {
                    declaration("TYPE_DETAIL", node, node.getName(), nativeTypeOwner(node));
                    lexical("TYPE", node.getName(), self(node));
                    return true;
                }
                @Override public boolean visit(AnonymousClassDeclaration node) {
                    if (node.getParent() instanceof ClassInstanceCreation creation)
                        sourceOccurrence("declaration", "TYPE_DETAIL", creation, creation,
                                nativeTypeOwner(creation));
                    return true;
                }
                @Override public boolean visit(MethodDeclaration node) {
                    declaration("EXECUTABLE_DETAIL", node, node.getName(), parentOwner(node));
                    lexical("METHOD", node.getName(), self(node));
                    return true;
                }
                @Override public boolean visit(AnnotationTypeMemberDeclaration node) {
                    declaration("EXECUTABLE_DETAIL", node, node.getName(), parentOwner(node));
                    lexical("METHOD", node.getName(), self(node));
                    if (node.getDefault() != null) {
                        sourceOccurrence("annotation.member", "DEFAULT", node.getName(), node,
                                self(node));
                        annotationValue(node.getDefault(), self(node), "default");
                    }
                    return true;
                }
                @Override public boolean visit(FieldDeclaration node) {
                    String owner = nearestType(node);
                    boolean staticField = Modifier.isStatic(node.getModifiers());
                    for (Object value : node.fragments()) {
                        VariableDeclarationFragment fragment = (VariableDeclarationFragment) value;
                        declaration("FIELD_DETAIL", node, fragment.getName(), owner);
                        lexical("FIELD", fragment.getName(), self(fragment));
                        if (fragment.getInitializer() != null) {
                            String initializer = initializerOwner(node, staticField);
                            sourceOccurrence("declaration", "INITIALIZER", fragment.getInitializer(),
                                    fragment.getInitializer(), initializer);
                        }
                    }
                    return true;
                }
                @Override public boolean visit(EnumConstantDeclaration node) {
                    String owner = nearestType(node);
                    declaration("FIELD_DETAIL", node, node.getName(), owner);
                    lexical("FIELD", node.getName(), self(node));
                    String initializer = initializerOwner(node, true);
                    sourceOccurrence("declaration", "INITIALIZER", node, node, initializer);
                    return true;
                }
                @Override public boolean visit(Initializer node) {
                    String owner = initializerOwner(node, Modifier.isStatic(node.getModifiers()));
                    sourceOccurrence("declaration", "INITIALIZER", node, node, owner);
                    return true;
                }
                @Override public boolean visit(SingleVariableDeclaration node) {
                    String kind = node.getParent() instanceof RecordDeclaration ? "RECORD_COMPONENT"
                            : node.getParent() instanceof MethodDeclaration
                            || node.getParent() instanceof LambdaExpression ? "PARAMETER" : "LOCAL";
                    String owner = node.getParent() instanceof RecordDeclaration
                            ? self(node.getParent()) : executableOwner(node);
                    declaration(kind, node, node.getName(), owner);
                    if (!(node.getParent() instanceof RecordDeclaration))
                        lexical(node.getParent() instanceof MethodDeclaration ? "PARAMETER" : "LOCAL",
                                node.getName(), executableOwner(node));
                    return true;
                }
                @Override public boolean visit(VariableDeclarationFragment node) {
                    if (node.getParent() instanceof FieldDeclaration) return true;
                    declaration("LOCAL", node, node.getName(), executableOwner(node));
                    lexical("LOCAL", node.getName(), executableOwner(node));
                    return true;
                }
                @Override public boolean visit(PackageDeclaration node) {
                    declaration("PACKAGE", node, node.getName(), "FILE"); return true;
                }
                @Override public boolean visit(PrimitiveType node) { typeUse(node); return true; }
                @Override public boolean visit(SimpleType node) { typeUse(node); return true; }
                @Override public boolean visit(QualifiedType node) { typeUse(node); return true; }
                @Override public boolean visit(NameQualifiedType node) { typeUse(node); return true; }
                @Override public boolean visit(WildcardType node) { typeUse(node); return true; }
                @Override public boolean visit(ArrayType node) { typeUse(node); return true; }
                @Override public boolean visit(ParameterizedType node) { typeUse(node); return true; }
                private void typeUse(Type node) {
                    if (node instanceof AnnotatableType value && !value.annotations().isEmpty())
                        sourceOccurrence("declaration", "TYPE_USE", node, node, parentOwner(node));
                }
            });
        }

        private boolean hasExplicitRecordAccessor(RecordDeclaration record,
                                                  SingleVariableDeclaration component) {
            for (Object body : record.bodyDeclarations()) {
                if (!(body instanceof MethodDeclaration method)
                        || method.isConstructor() || !method.parameters().isEmpty()
                        || !method.getName().getIdentifier().equals(component.getName().getIdentifier())
                        || !Modifier.isPublic(method.getModifiers()) || Modifier.isStatic(method.getModifiers())
                        || Modifier.isPrivate(method.getModifiers()) || Modifier.isProtected(method.getModifiers())
                        || Modifier.isAbstract(method.getModifiers()) || Modifier.isNative(method.getModifiers())
                        || !method.typeParameters().isEmpty() || !method.thrownExceptionTypes().isEmpty()
                        || method.getReturnType2() == null || method.getBody() == null
                        || (method.getFlags() & (ASTNode.MALFORMED | ASTNode.RECOVERED)) != 0) continue;
                // Resolve only source-AST types, never mapper declarations or callback tokens.
                IVariableBinding componentBinding = component.resolveBinding();
                IMethodBinding methodBinding = method.resolveBinding();
                if (componentBinding != null && methodBinding != null
                        && !componentBinding.getType().isRecovered()
                        && !methodBinding.getReturnType().isRecovered()) {
                    if (componentBinding.getType().isEqualTo(methodBinding.getReturnType())) return true;
                } else if (accessorType(component.getType(), component.getExtraDimensions()
                                + (component.isVarargs() ? 1 : 0))
                        .equals(accessorType(method.getReturnType2(), method.getExtraDimensions()))) {
                    return true;
                }
            }
            return false;
        }

        private String accessorType(Type type, int extraDimensions) {
            // Type-use annotations do not change the component's Java type. Work on a copy
            // so the independent traversal keeps all original annotation/span occurrences.
            Type copy = (Type) ASTNode.copySubtree(AST.newAST(AST.getJLSLatest(), false), type);
            copy.accept(new ASTVisitor() {
                @Override public void preVisit(ASTNode node) {
                    for (Object value : node.structuralPropertiesForType()) {
                        StructuralPropertyDescriptor property = (StructuralPropertyDescriptor) value;
                        if (property.isChildListProperty() && property.getId().equals("annotations"))
                            ((List<?>) node.getStructuralProperty(property)).clear();
                    }
                }
            });
            return copy.toString().replaceAll("\\s+", "") + "[]".repeat(extraDimensions);
        }

        private void collectInvocations() {
            unit.accept(new ASTVisitor() {
                @Override public boolean visit(MethodInvocation node) {
                    invocation("METHOD_INVOCATION", node); return true;
                }
                @Override public boolean visit(SuperMethodInvocation node) {
                    invocation("METHOD_INVOCATION", node); return true;
                }
                @Override public boolean visit(ClassInstanceCreation node) {
                    invocation("CONSTRUCTOR_INVOCATION", node); return true;
                }
                @Override public boolean visit(EnumConstantDeclaration node) {
                    invocation("ENUM_CONSTANT_CONSTRUCTION", node); return true;
                }
                @Override public boolean visit(ConstructorInvocation node) {
                    invocation("EXPLICIT_CONSTRUCTOR_INVOCATION", node); return true;
                }
                @Override public boolean visit(SuperConstructorInvocation node) {
                    invocation("EXPLICIT_CONSTRUCTOR_INVOCATION", node); return true;
                }
                @Override public boolean visit(ExpressionMethodReference node) {
                    invocation("METHOD_REFERENCE", node); return true;
                }
                @Override public boolean visit(TypeMethodReference node) {
                    invocation("METHOD_REFERENCE", node); return true;
                }
                @Override public boolean visit(SuperMethodReference node) {
                    invocation("METHOD_REFERENCE", node); return true;
                }
                @Override public boolean visit(CreationReference node) {
                    invocation("CONSTRUCTOR_REFERENCE", node); return true;
                }
                private void invocation(String kind, ASTNode node) {
                    sourceOccurrence("invocation", kind, node, node, executableOwner(node));
                }
            });
        }

        private void collectStructuralRelations() {
            unit.accept(new ASTVisitor() {
                @Override public boolean visit(TypeDeclaration node) {
                    if (node.getSuperclassType() != null)
                        specialized("EXTENDS", self(node), node.getSuperclassType());
                    for (Object value : node.superInterfaceTypes())
                        specialized(node.isInterface() ? "EXTENDS" : "IMPLEMENTS",
                                self(node), (Type) value);
                    return true;
                }
                @Override public boolean visit(EnumDeclaration node) {
                    for (Object value : node.superInterfaceTypes())
                        specialized("IMPLEMENTS", self(node), (Type) value);
                    return true;
                }
                @Override public boolean visit(RecordDeclaration node) {
                    for (Object value : node.superInterfaceTypes())
                        specialized("IMPLEMENTS", self(node), (Type) value);
                    return true;
                }
                @Override public boolean visit(FieldDeclaration node) {
                    for (Object value : node.fragments())
                        specialized("FIELD_TYPE", self((ASTNode) value), node.getType());
                    return true;
                }
                @Override public boolean visit(SingleVariableDeclaration node) {
                    specialized("PARAMETER_TYPE", self(node), node.getType()); return true;
                }
                @Override public boolean visit(VariableDeclarationStatement node) {
                    for (Object value : node.fragments())
                        specialized("GENERAL_TYPE_REFERENCE", self((ASTNode) value), node.getType());
                    return true;
                }
                @Override public boolean visit(VariableDeclarationExpression node) {
                    for (Object value : node.fragments())
                        specialized("GENERAL_TYPE_REFERENCE", self((ASTNode) value), node.getType());
                    return true;
                }
                @Override public boolean visit(MethodDeclaration node) {
                    if (!node.isConstructor() && node.getReturnType2() != null)
                        specialized("RETURN_TYPE", self(node), node.getReturnType2());
                    return true;
                }
                @Override public boolean visit(AnnotationTypeMemberDeclaration node) {
                    specialized("RETURN_TYPE", self(node), node.getType()); return true;
                }
                @Override public boolean visit(ClassInstanceCreation node) {
                    relation("CONSTRUCTS_TYPE", executableOwner(node), node.getType()); return true;
                }
                @Override public boolean visit(EnumConstantDeclaration node) {
                    relation("CONSTRUCTS_TYPE", executableOwner(node), node.getName()); return true;
                }
                @Override public boolean visit(CreationReference node) {
                    relation("CONSTRUCTS_TYPE", executableOwner(node), node.getType());
                    relation("REFERENCES_EXECUTABLE", executableOwner(node), node);
                    return true;
                }
                @Override public boolean visit(ExpressionMethodReference node) {
                    relation("REFERENCES_EXECUTABLE", executableOwner(node), node); return true;
                }
                @Override public boolean visit(TypeMethodReference node) {
                    relation("REFERENCES_EXECUTABLE", executableOwner(node), node); return true;
                }
                @Override public boolean visit(SuperMethodReference node) {
                    relation("REFERENCES_EXECUTABLE", executableOwner(node), node); return true;
                }
                @Override public void endVisit(TypeDeclaration node) { nesting(node); }
                @Override public void endVisit(EnumDeclaration node) { nesting(node); }
                @Override public void endVisit(RecordDeclaration node) { nesting(node); }
                @Override public void endVisit(AnnotationTypeDeclaration node) { nesting(node); }
                private void nesting(AbstractTypeDeclaration node) {
                    String owner = parentOwner(node);
                    if (!owner.equals("FILE") && owner.startsWith("TYPE:"))
                        relation("NESTED_TYPE", owner, node.getName());
                }
                private void specialized(String kind, String owner, Type type) {
                    specializedTypes.put(type, true);
                    relation(kind, owner, type);
                }
                private void relation(String kind, String owner, ASTNode node) {
                    sourceOccurrence("structural_relation", kind, node, node, owner);
                }
            });
            unit.accept(new ASTVisitor() {
                @Override public void preVisit(ASTNode node) {
                    if (!(node instanceof Type type) || specializedTypes.containsKey(type)) return;
                    String owner = type.getParent() instanceof ClassInstanceCreation creation
                            && creation.getType() == type
                            && creation.getAnonymousClassDeclaration() != null
                            ? executableOwner(creation) : semanticOwner(type);
                    sourceOccurrence("structural_relation", "GENERAL_TYPE_REFERENCE", type, type,
                            owner);
                }
            });
        }

        private void collectAnnotations() {
            unit.accept(new ASTVisitor() {
                @Override public boolean visit(MarkerAnnotation node) { annotation(node); return true; }
                @Override public boolean visit(SingleMemberAnnotation node) { annotation(node); return true; }
                @Override public boolean visit(NormalAnnotation node) { annotation(node); return true; }
                private void annotation(Annotation node) {
                    if (isNestedAnnotation(node)) return;
                    for (String owner : annotationOwners(node)) {
                        sourceOccurrence("annotation.application", "APPLICATION", node, node, owner);
                        if (node instanceof SingleMemberAnnotation single) {
                            synthetic("annotation.member", "EXPLICIT", "MEMBER", owner,
                                    spanAnchor(node) + "|value");
                            annotationValue(single.getValue(), owner, "value");
                        } else if (node instanceof NormalAnnotation normal) {
                            for (Object value : normal.values()) {
                                MemberValuePair pair = (MemberValuePair) value;
                                sourceOccurrence("annotation.member", "EXPLICIT", pair.getName(), pair, owner);
                                annotationValue(pair.getValue(), owner,
                                        pair.getName().getIdentifier());
                            }
                        }
                    }
                }
                private boolean isNestedAnnotation(Annotation node) {
                    ASTNode current = node.getParent();
                    while (current != null) {
                        if (current instanceof Annotation) return true;
                        if (current instanceof BodyDeclaration
                                || current instanceof VariableDeclaration) return false;
                        current = current.getParent();
                    }
                    return false;
                }
            });
        }

        private void annotationValue(Expression expression, String owner, String path) {
            String kind;
            if (expression instanceof ArrayInitializer) kind = "ARRAY";
            else if (expression instanceof Annotation) kind = "NESTED_ANNOTATION";
            else if (expression instanceof TypeLiteral) kind = "CLASS_LITERAL";
            else if (expression instanceof StringLiteral || expression instanceof CharacterLiteral
                    || expression instanceof BooleanLiteral || expression instanceof NumberLiteral
                    || expression instanceof NullLiteral) kind = "LITERAL";
            else if (expression instanceof Name) kind = "ENUM_OR_CONSTANT";
            else kind = "EXPRESSION";
            sourceOccurrence("annotation.value", kind, expression, expression, owner + "|" + path);
            if (expression instanceof ArrayInitializer array) {
                for (int index = 0; index < array.expressions().size(); index++)
                    annotationValue((Expression) array.expressions().get(index), owner,
                            path + '[' + index + ']');
            } else if (expression instanceof NormalAnnotation nested) {
                for (Object value : nested.values()) {
                    MemberValuePair pair = (MemberValuePair) value;
                    sourceOccurrence("annotation.member", "EXPLICIT", pair.getName(), pair,
                            owner + "|" + path);
                    annotationValue(pair.getValue(), owner,
                            path + '.' + pair.getName().getIdentifier());
                }
            } else if (expression instanceof SingleMemberAnnotation nested) {
                synthetic("annotation.member", "EXPLICIT", "MEMBER", owner,
                        path + "|value");
                annotationValue(nested.getValue(), owner, path + ".value");
            }
        }

        private void collectComments() {
            List<OwnerRegion> regions = new ArrayList<>();
            unit.accept(new ASTVisitor() {
                @Override public boolean visit(TypeDeclaration node) {
                    region(node, self(node)); return true;
                }
                @Override public boolean visit(EnumDeclaration node) {
                    region(node, self(node)); return true;
                }
                @Override public boolean visit(RecordDeclaration node) {
                    region(node, self(node)); return true;
                }
                @Override public boolean visit(AnnotationTypeDeclaration node) {
                    region(node, self(node)); return true;
                }
                @Override public boolean visit(AnonymousClassDeclaration node) {
                    if (node.getParent() instanceof ClassInstanceCreation creation)
                        region(creation, self(node));
                    return true;
                }
                @Override public boolean visit(MethodDeclaration node) {
                    region(node, self(node)); return true;
                }
                @Override public boolean visit(AnnotationTypeMemberDeclaration node) {
                    region(node, self(node)); return true;
                }
                @Override public boolean visit(FieldDeclaration node) {
                    if (!node.fragments().isEmpty()) region(node, self((ASTNode) node.fragments().getFirst()));
                    return true;
                }
                @Override public boolean visit(EnumConstantDeclaration node) {
                    region(node, self(node)); return true;
                }
                private void region(ASTNode node, String owner) {
                    if (node.getStartPosition() >= 0 && node.getLength() >= 0)
                        regions.add(new OwnerRegion(node.getStartPosition(),
                                node.getStartPosition() + node.getLength(), owner));
                }
            });
            @SuppressWarnings("unchecked") List<Comment> comments = unit.getCommentList();
            for (Comment comment : comments) {
                String kind = comment instanceof Javadoc ? "JAVADOC"
                        : comment instanceof LineComment ? "LINE" : "BLOCK";
                String owner = comment instanceof Javadoc && comment.getParent() != null
                        ? commentDocTarget(comment.getParent())
                        : regions.stream().filter(value -> value.start <= comment.getStartPosition()
                                        && value.end >= comment.getStartPosition() + comment.getLength())
                                .min(java.util.Comparator.comparingInt(OwnerRegion::length))
                                .map(OwnerRegion::owner).orElse("FILE");
                sourceOccurrence("comment", kind, comment, comment, owner);
            }
        }

        private String commentDocTarget(ASTNode parent) {
            if (parent instanceof FieldDeclaration field && !field.fragments().isEmpty())
                return self((ASTNode) field.fragments().getFirst());
            if (parent instanceof AbstractTypeDeclaration
                    || parent instanceof MethodDeclaration
                    || parent instanceof AnnotationTypeMemberDeclaration
                    || parent instanceof EnumConstantDeclaration)
                return self(parent);
            return "FILE";
        }

        private void collectAnonymousConstructorTerminals() {
            unit.accept(new ASTVisitor() {
                @Override public boolean visit(AnonymousClassDeclaration node) {
                    String owner = self(node);
                    synthetic("declaration", "EXECUTABLE_DETAIL", "ANONYMOUS_CONSTRUCTOR",
                            owner, owner + "|constructor");
                    return true;
                }
            });
        }

        private void collectImplicitConstructors() {
            unit.accept(new ASTVisitor() {
                @Override public boolean visit(TypeDeclaration node) {
                    if (!node.isInterface() && !hasAnyConstructor(node.bodyDeclarations()))
                        implicitConstructor(node);
                    return true;
                }

                @Override public boolean visit(EnumDeclaration node) {
                    if (!hasAnyConstructor(node.bodyDeclarations())) implicitConstructor(node);
                    String owner = self(node);
                    synthetic("declaration", "EXECUTABLE_DETAIL", "ENUM_HELPER", owner, "values");
                    synthetic("declaration", "EXECUTABLE_DETAIL", "ENUM_HELPER", owner, "valueOf");
                    return true;
                }

                @Override public boolean visit(RecordDeclaration node) {
                    List<String> componentTypes = node.recordComponents().stream()
                            .map(value -> parameterType((SingleVariableDeclaration) value)).toList();
                    boolean hasCanonical = false;
                    for (Object value : node.bodyDeclarations()) {
                        if (!(value instanceof MethodDeclaration declaration)
                                || !declaration.isConstructor()) continue;
                        List<String> parameterTypes = declaration.parameters().stream()
                                .map(parameter -> parameterType((SingleVariableDeclaration) parameter))
                                .toList();
                        if (isCompactConstructor(declaration)
                                || parameterTypes.equals(componentTypes)) {
                            hasCanonical = true;
                            break;
                        }
                    }
                    if (!hasCanonical) implicitConstructor(node);
                    return true;
                }

                private boolean hasAnyConstructor(List<?> bodyDeclarations) {
                    return bodyDeclarations.stream().filter(MethodDeclaration.class::isInstance)
                            .map(MethodDeclaration.class::cast)
                            .anyMatch(MethodDeclaration::isConstructor);
                }

                private String parameterType(SingleVariableDeclaration parameter) {
                    return parameter.getType().toString()
                            + "[]".repeat(parameter.getExtraDimensions());
                }

                private boolean isCompactConstructor(MethodDeclaration declaration) {
                    try {
                        return (boolean) MethodDeclaration.class
                                .getMethod("isCompactConstructor").invoke(declaration);
                    } catch (ReflectiveOperationException ignored) {
                        return false;
                    }
                }

                private void implicitConstructor(AbstractTypeDeclaration type) {
                    String owner = self(type);
                    synthetic("declaration", "EXECUTABLE_DETAIL", "IMPLICIT_CONSTRUCTOR",
                            owner, "synthetic:IMPLICIT_CONSTRUCTOR:" + owner);
                }
            });
        }

        private void declaration(String kind, ASTNode extent, ASTNode occurrence, String owner) {
            sourceOccurrence("declaration", kind, occurrence, extent, owner);
        }

        private void lexical(String role, ASTNode occurrence, String owner) {
            sourceOccurrence("lexical.identifier", role, occurrence, occurrence, owner);
        }

        private void sourceOccurrence(
                String family, String kind, ASTNode occurrence, ASTNode extent, String owner) {
            SourceSpan occurrenceSpan = span(occurrence);
            SourceSpan extentSpan = span(extent);
            if (occurrenceSpan == null || extentSpan == null) return;
            output.add(new IndependentJavaOccurrence(family, kind, occurrenceSpan, extentSpan,
                    owner, null, null, source.slice(occurrenceSpan)));
        }

        private void synthetic(String family, String kind, String syntheticKind,
                               String owner, String anchor) {
            output.add(new IndependentJavaOccurrence(family, kind, null, null, owner,
                    syntheticKind, anchor, null));
        }

        private SourceSpan span(ASTNode node) {
            if (node == null || node.getStartPosition() < 0 || node.getLength() < 0) return null;
            try {
                return source.coordinates().spanFromUtf16(source.fileId(), node.getStartPosition(),
                        node.getStartPosition() + node.getLength());
            } catch (IllegalArgumentException invalidRange) {
                return null;
            }
        }

        private String anchor(String kind, ASTNode node) {
            SourceSpan value = span(node);
            return value == null ? kind + ":UNAVAILABLE"
                    : kind + ':' + value.startUtf8Byte() + ':' + value.endUtf8Byte();
        }

        private String spanAnchor(ASTNode node) {
            SourceSpan value = span(node);
            return value == null ? "UNAVAILABLE"
                    : value.startUtf8Byte() + ":" + value.endUtf8Byte();
        }

        private String self(ASTNode node) {
            String value = declarationAnchors.get(node);
            if (value != null) return value;
            if (node instanceof FieldDeclaration field && !field.fragments().isEmpty())
                return self((ASTNode) field.fragments().getFirst());
            return selfOrOwner(node);
        }

        private String selfOrOwner(ASTNode node) {
            ASTNode current = node;
            while (current != null) {
                String value = declarationAnchors.get(current);
                if (value != null) return value;
                current = current.getParent();
            }
            return "FILE";
        }

        private String parentOwner(ASTNode node) {
            return node.getParent() == null ? "FILE" : selfOrOwner(node.getParent());
        }

        private String nativeTypeOwner(ASTNode node) {
            ASTNode current = node.getParent();
            while (current != null) {
                String value = declarationAnchors.get(current);
                if (value != null && (value.startsWith("TYPE:")
                        || value.startsWith("ANONYMOUS_TYPE:")
                        || value.startsWith("EXECUTABLE:"))) return value;
                current = current.getParent();
            }
            return "FILE";
        }

        private String nearestType(ASTNode node) {
            ASTNode current = node.getParent();
            while (current != null) {
                String value = declarationAnchors.get(current);
                if (value != null && (value.startsWith("TYPE:")
                        || value.startsWith("ANONYMOUS_TYPE:"))) return value;
                current = current.getParent();
            }
            return "FILE";
        }

        private String occurrenceOwner(ASTNode node) {
            ASTNode current = node;
            while (current != null) {
                String value = declarationAnchors.get(current);
                if (value != null) return value;
                current = current.getParent();
            }
            return "FILE";
        }

        private String semanticOwner(ASTNode node) {
            ASTNode current = node;
            while (current != null) {
                if (current instanceof Initializer)
                    return anchor("INITIALIZER", current);
                if (current instanceof EnumConstantDeclaration)
                    return anchor("INITIALIZER", current);
                if (current instanceof Expression expression
                        && current.getParent() instanceof VariableDeclarationFragment fragment
                        && fragment.getParent() instanceof FieldDeclaration
                        && fragment.getInitializer() == expression)
                    return anchor("INITIALIZER", current);
                String value = declarationAnchors.get(current);
                if (value != null) return value;
                current = current.getParent();
            }
            return "FILE";
        }

        private String executableOwner(ASTNode node) {
            ASTNode current = node;
            while (current != null) {
                if (current instanceof MethodDeclaration
                        || current instanceof AnnotationTypeMemberDeclaration)
                    return self(current);
                if (current instanceof Initializer initializer)
                    return initializerOwner(initializer, Modifier.isStatic(initializer.getModifiers()));
                if (current instanceof FieldDeclaration field)
                    return initializerOwner(field, Modifier.isStatic(field.getModifiers()));
                if (current instanceof EnumConstantDeclaration constant)
                    return initializerOwner(constant, true);
                current = current.getParent();
            }
            return "NO_EXECUTABLE_OWNER";
        }

        private record OwnerRegion(int start, int end, String owner) {
            private int length() { return end - start; }
        }

        private String initializerOwner(ASTNode site, boolean isStatic) {
            String type = nearestType(site);
            String kind = isStatic ? "STATIC_INITIALIZER" : "INSTANCE_INITIALIZER";
            String anchor = "synthetic:" + kind + ':' + type;
            if (initializerExecutables.add(anchor))
                synthetic("declaration", "EXECUTABLE_DETAIL", kind, type, anchor);
            return anchor;
        }

        private List<String> annotationOwners(Annotation node) {
            ASTNode parent = node.getParent();
            if (parent instanceof VariableDeclarationStatement statement) {
                List<String> result = new ArrayList<>();
                for (Object fragment : statement.fragments()) result.add(self((ASTNode) fragment));
                return result;
            }
            if (parent instanceof VariableDeclarationExpression expression) {
                List<String> result = new ArrayList<>();
                for (Object fragment : expression.fragments()) result.add(self((ASTNode) fragment));
                return result;
            }
            if (parent instanceof FieldDeclaration field && !field.fragments().isEmpty())
                return List.of(self((ASTNode) field.fragments().getFirst()));
            return List.of(occurrenceOwner(node));
        }
    }
}
